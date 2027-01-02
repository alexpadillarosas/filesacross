# Settings for this computer only, read by start.sh and the checks. Everything here is public:
# the passwords are fake, and the server refuses them in production.
export QUARKUS_PROFILE=dev

# The Compose project, which names the database's container and its data.
export FILESACROSS_COMPOSE_PROJECT=${FILESACROSS_COMPOSE_PROJECT:-filesacross}

export FILESACROSS_HTTP_PORT=${FILESACROSS_HTTP_PORT:-18080}
export FILESACROSS_DB_PORT=${FILESACROSS_DB_PORT:-24329}
export FILESACROSS_STORE_PORT=${FILESACROSS_STORE_PORT:-24332}
export FILESACROSS_STAFF_ORIGIN=${FILESACROSS_STAFF_ORIGIN:-http://app.localhost:15173}
export FILESACROSS_VISITOR_ORIGIN=${FILESACROSS_VISITOR_ORIGIN:-http://secure.localhost:15174}

export FILESACROSS_DB_URL="jdbc:postgresql://127.0.0.1:$FILESACROSS_DB_PORT/filesacross"
export FILESACROSS_DB_USER=filesacross_app
export FILESACROSS_DB_PASSWORD=dev-only-app-password
export FILESACROSS_AUTHENTICATOR_KEY=dev-only-authenticator-key
# No email leaves this computer: each one becomes a file in this folder.
export FILESACROSS_EMAIL=${FILESACROSS_EMAIL:-$PWD/target/emails}
# Files such as signed forms lie in a folder, too.
export FILESACROSS_FILES=${FILESACROSS_FILES:-$PWD/target/files}
# The files that practices send go to a store on this computer, which start.sh starts. The program that
# asks it reads the lines that begin with INCOMING.
export FILESACROSS_UPLOADS=${FILESACROSS_UPLOADS:-http://127.0.0.1:$FILESACROSS_STORE_PORT/incoming}
export INCOMING_ADDRESS=$FILESACROSS_UPLOADS
export RECORDS_ADDRESS=${FILESACROSS_UPLOADS%/*}/records
export LOCKED_ADDRESS=${FILESACROSS_UPLOADS%/*}/locked
export INCOMING_KEY=dev-only-store
export INCOMING_SECRET=dev-only-store-secret
export FILESACROSS_SENDING_ADDRESS=no-reply@filesacross.com
# Forms can be emailed to whoever signs them. Not in production yet.
export FILESACROSS_FORM_BY_EMAIL_ENABLED=${FILESACROSS_FORM_BY_EMAIL_ENABLED:-true}
export FILESACROSS_PAPER_FORM_ENABLED=${FILESACROSS_PAPER_FORM_ENABLED:-true}
# Practices can switch their public page on. Not in production yet: there the server doesn't start with it.
export FILESACROSS_PUBLIC_PAGES=${FILESACROSS_PUBLIC_PAGES-open}
# Makes the links with which Old Practices send files.
export FILESACROSS_LINK_KEY_VERSION=1
export FILESACROSS_LINK_KEY=dev-only-link-key
export FILESACROSS_MIGRATION_DB_USER=filesacross_migrator
export FILESACROSS_MIGRATION_DB_PASSWORD=dev-only-migrator-password
export FILESACROSS_DISPOSAL_DB_USER=filesacross_disposal
export FILESACROSS_DISPOSAL_DB_PASSWORD=dev-only-disposal-password
