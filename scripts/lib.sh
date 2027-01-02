# Shared by start.sh, check.sh and scripts/e2e.sh. Works with the old bash of macOS.

PIDS=""
DATABASE_STARTED=""
STORE_STARTED=""

say() { printf '%s\n' "$@"; }
fail() { printf '%s\n' "$@" >&2; exit 1; }

need_node() {
  command -v node >/dev/null || fail "Node.js is missing. Install version $(cat .node-version)."
  node -e 'const [major, minor] = process.versions.node.split(".").map(Number);
    process.exit(major === 26 && minor >= 13 ? 0 : 1)' ||
    fail "Node.js $(node --version) is not supported. Install version $(cat .node-version)."
}

need_java() {
  command -v java >/dev/null || fail "Java is missing. Install Amazon Corretto 25."
  # Not the first line: with JAVA_TOOL_OPTIONS set, that one is about the options.
  case "$(java -version 2>&1 | grep ' version "' | head -n 1)" in
    *\"25.* | *\"25\"*) ;;
    *) fail "Java 25 is needed. Install Amazon Corretto 25, and check JAVA_HOME." ;;
  esac
}

# The server on this computer asks its store with infra/server/bin/upload-one, as production does.
need_python() {
  python3 -c 'import sys; sys.exit(sys.version_info < (3, 9))' 2>/dev/null ||
    fail "Python 3 is missing. Install version 3.9 or a newer one."
}

need_docker() {
  command -v docker >/dev/null || fail "Docker is missing. Install Docker Desktop."
  docker info >/dev/null 2>&1 || fail "Docker is not running. Start Docker Desktop, then try again."
}

need_free_port() {
  # From 49152 up, Docker gives ports to any container by chance, also to the database of a test. Two
  # programs then share it without noticing.
  [ "$1" -lt 49152 ] || fail "Port $1 can be given to another program at any time. Use a lower one."
  node -e 'const server = require("node:net").createServer();
    server.on("error", () => process.exit(1));
    server.listen(Number(process.argv[1]), "127.0.0.1", () => server.close());' "$1" ||
    fail "Port $1 is used by another program. Stop that program, then try again."
}

# The libraries of package-lock.json, installed again only after it changes.
install_libraries() {
  if [ ! -f node_modules/.package-lock.json ] ||
    [ package-lock.json -nt node_modules/.package-lock.json ]; then
    npm ci --no-audit || return 1
    touch node_modules/.package-lock.json
  fi
}

port_of() {
  node -p 'const { port, protocol } = new URL(process.argv[1]);
    port || (protocol === "https:" ? 443 : 80)' "$1"
}

compose() { docker compose -p "$FILESACROSS_COMPOSE_PROJECT" "$@"; }

# Starts the database, or uses the one that runs already.
start_database() {
  if [ -n "$(compose ps --status running -q database)" ]; then
    say "The database is already running, and will be left running"
    [ "$(compose port database 5432)" = "127.0.0.1:$FILESACROSS_DB_PORT" ] ||
      fail "The running database doesn't use port $FILESACROSS_DB_PORT. Stop it, then try again."
    waited=0
    until compose exec -T database pg_isready -q -h 127.0.0.1 -U postgres -d filesacross; do
      waited=$((waited + 1))
      [ "$waited" -lt 60 ] || fail "The running database doesn't answer."
      sleep 1
    done
  else
    need_free_port "$FILESACROSS_DB_PORT"
    DATABASE_STARTED=yes
    compose up --detach --wait --quiet-pull database || fail "The database did not start."
  fi
}

# Starts the store of incoming files, or uses the one that runs already.
start_store() {
  if [ -n "$(compose ps --status running -q store)" ]; then
    say "The store of files is already running, and will be left running"
    [ "$(compose port store 9000)" = "127.0.0.1:$FILESACROSS_STORE_PORT" ] ||
      fail "The running store of files doesn't use port $FILESACROSS_STORE_PORT. Stop it, then try again."
  else
    need_free_port "$FILESACROSS_STORE_PORT"
    STORE_STARTED=yes
    compose up --detach --quiet-pull store || fail "The store of files did not start."
  fi
  # This also makes the places for the files, so it shows that the store can be used. The second is for what was
  # received: see LocalRecordStore.
  waited=0
  until compose exec -T \
    -e "MC_HOST_own=${FILESACROSS_UPLOADS%%:*}://$INCOMING_KEY:$INCOMING_SECRET@127.0.0.1:9000" \
    store mc --insecure mb --ignore-existing "own/${FILESACROSS_UPLOADS##*/}" own/records own/locked >/dev/null 2>&1; do
    waited=$((waited + 1))
    [ "$waited" -lt 60 ] || fail "The store of files doesn't answer."
    sleep 1
  done
}

# Applies infra/database/create-roles.sh as it is now. A new database runs it by itself, but an
# existing one would never get a later change.
create_roles() {
  compose exec -T -e "FILESACROSS_DB_PASSWORD=$FILESACROSS_DB_PASSWORD" \
    -e "FILESACROSS_MIGRATION_DB_PASSWORD=$FILESACROSS_MIGRATION_DB_PASSWORD" \
    -e "FILESACROSS_DISPOSAL_DB_PASSWORD=$FILESACROSS_DISPOSAL_DB_PASSWORD" \
    -e POSTGRES_USER=postgres database sh -s <infra/database/create-roles.sh
}

# $1: folder of the built server
migrate() { java -jar "$1/quarkus-run.jar" migrate; }

# Runs a program in the background and remembers it.
start_program() {
  "$@" &
  PIDS="$PIDS $!"
}

# One question, which never takes longer than 2 seconds.
answers() {
  node -e 'const { port, host, pathname, protocol } = new URL(process.argv[1]);
    setTimeout(() => process.exit(1), 2000);
    // This computer is asked in any case, so a certificate of its own is fine.
    require(protocol === "https:" ? "node:https" : "node:http")
      .get({ host: "127.0.0.1", port, path: pathname, headers: { host }, rejectUnauthorized: false },
        (answer) => process.exit(answer.statusCode === 200 ? 0 : 1))
      .on("error", () => process.exit(1));' "$1"
}

# $1: address, $2: seconds
wait_for() {
  limit=$((SECONDS + $2))
  until answers "$1"; do
    all_programs_run || fail "One of the programs stopped by itself. See the messages above."
    [ "$SECONDS" -lt "$limit" ] || fail "$1 did not answer within $2 seconds."
    sleep 0.2
  done
}

all_programs_run() {
  for pid in $PIDS; do
    kill -0 "$pid" 2>/dev/null || return 1
  done
}

stop_programs() {
  for pid in $PIDS; do
    kill "$pid" 2>/dev/null
  done
  for pid in $PIDS; do
    wait "$pid" 2>/dev/null
  done
  PIDS=""
}
