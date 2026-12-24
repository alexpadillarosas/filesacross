# Shared by start.sh, check.sh and scripts/e2e.sh. Works with the old bash of macOS.

PIDS=""
DATABASE_STARTED=""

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
  case "$(java -version 2>&1 | head -n 1)" in
    *\"25.*|*\"25\"*) ;;
    *) fail "Java 25 is needed. Install Amazon Corretto 25, and check JAVA_HOME." ;;
  esac
}

need_docker() {
  command -v docker >/dev/null || fail "Docker is missing. Install Docker Desktop."
  docker info >/dev/null 2>&1 || fail "Docker is not running. Start Docker Desktop, then try again."
}

need_free_port() {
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

port_of() { node -p 'new URL(process.argv[1]).port' "$1"; }

# $1: name of the Compose project
start_database() {
  COMPOSE_PROJECT=$1
  if [ -n "$(docker compose -p "$1" ps --status running -q database)" ]; then
    say "The database is already running, and will be left running"
  else
    need_free_port "$FILESACROSS_DB_PORT"
    DATABASE_STARTED=yes
    docker compose -p "$1" up --detach --wait --quiet-pull database || fail "The database did not start."
  fi
}

# $1: folder of the built server
migrate() { java -jar "$1/quarkus-run.jar" migrate; }

# Runs a program in the background and remembers it.
start_program() {
  "$@" &
  PIDS="$PIDS $!"
}

# $1: address, $2: seconds
wait_for() {
  node -e 'const [address, seconds] = process.argv.slice(1);
    const limit = Date.now() + Number(seconds) * 1000;
    const { hostname, port, host, pathname } = new URL(address);
    const ask = () => require("node:http")
      .get({ host: "127.0.0.1", port, path: pathname, headers: { host } }, (answer) =>
        answer.statusCode === 200 ? process.exit(0) : again())
      .on("error", again);
    const again = () => Date.now() < limit ? setTimeout(ask, 200) : process.exit(1);
    ask();' "$1" "$2" || fail "$1 did not answer within $2 seconds."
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
