# Servers and releases

Everything that runs FilesAcross on AWS. One small server in Sydney holds the web proxy (Caddy), the Java server and PostgreSQL.

**Nothing here has been applied or tested on AWS yet.** See [what was tested](#what-was-tested-and-what-was-not).

| File                       | What it is                                                                      |
| -------------------------- | ------------------------------------------------------------------------------- |
| `budget.yaml`              | Step 1: an email when spending gets near a limit                                |
| `server.yaml`              | Step 2: network, server, disks, address, logs and the store of release packages |
| `github-release.yaml`      | Step 3: lets GitHub install a release, and nothing else                         |
| `server/`                  | What the server runs: set-up, services, and the `filesacross-release` command   |
| `caddy/Caddyfile`          | The web proxy: HTTPS, security headers, visitor address, logs                   |
| `database/create-roles.sh` | The two database roles                                                          |
| `tests/`                   | The checks. Run them with `./check.sh infra migrations proxy release`           |

## Set it up

Do the steps in this order. Each one says what it creates, and what can't be undone. The three files are uploaded in the AWS console under **CloudFormation**, **Create stack**, **With new resources**, always in the region **Asia Pacific (Sydney), ap-southeast-2**. Before anything is created, the console lists it.

Never put an account number, a password or a price in this repository. It is public.

### 1. Spending alert

Upload `budget.yaml`, name the stack `filesacross-budget`, and enter the amount in US dollars and your email address.

- **Creates:** one budget with alerts at 50% and 90% of the amount, and when AWS expects to pass it.
- **To undo:** delete the stack.
- It warns. It doesn't stop anything, and AWS updates the numbers only a few times a day.

### 2. The two database passwords

In **Systems Manager**, **Parameter Store**, create two parameters of the type **SecureString**, with the standard tier and the key that AWS proposes:

- `/filesacross/production/db-password`
- `/filesacross/production/migration-db-password`

Each needs its own random value of 32 to 128 letters and digits, for example from `openssl rand -hex 24`. Don't keep a copy anywhere else: they can be replaced at any time, and the next release then uses the new ones.

- **Creates:** two stored values.
- **To undo:** delete them.

### 3. The server

Find the newest Amazon Linux image for this kind of server. In **Parameter Store**, **Public parameters**, choose `ami-amazon-linux-latest` and copy the value of `al2023-ami-kernel-default-arm64`. It starts with `ami-`.

Upload `server.yaml`, name the stack `filesacross-server`, and enter:

| Parameter                  | Value                                              |
| -------------------------- | -------------------------------------------------- |
| `StaffHost`, `VisitorHost` | `app.filesacross.com` and `secure.filesacross.com` |
| `GitHubRepository`         | The name of this repository, as owner/name         |
| `SetupCommit`              | The full commit on `main` that you want to use     |
| `ImageId`                  | The value that you copied                          |
| The others                 | Leave them as they are                             |

- **Creates:** a network, a server, an encrypted system disk, an encrypted database disk, a fixed address, a store for release packages, four logs that keep 90 days, and the server's own access rights. **From here on it costs money**, also while the server is switched off: the disks and the address are still charged.
- **Can't be undone:** the database disk can grow but never shrink. Deleting the database disk or a stored password loses it.
- **To undo:** delete the stack. The database disk, the store and the logs stay on purpose, and are charged until you delete them by hand.

The server prepares itself in about 10 minutes. To look at it, see [Work on the server](#work-on-the-server), then run `cloud-init status --long`. It must say `done`.

### 4. The web addresses

In Cloudflare, add an **A record** for `app` and one for `secure`. Both get the `PublicAddress` from the **Outputs** of the stack. Set both to **DNS only** (grey cloud). With the orange cloud, Cloudflare could read everything, and the server would see Cloudflare's address instead of the visitor's.

- **To undo:** delete the two records.
- The server gets its certificates by itself, after the first release. Every certificate appears in a public list, so the two names become public then. That can't be undone.

### 5. The approval in GitHub

Do this **before** step 6. In the repository's **Settings**, **Environments**, create `production`:

- **Required reviewers:** yourself. Leave "Prevent self-review" off, or you can't approve your own releases.
- **Deployment branches:** only `main`.

The release workflow refuses to run without a required reviewer.

### 6. GitHub's access to AWS

GitHub names this repository in its own way. This shows it:

```sh
gh api repos/OWNER/NAME/actions/oidc/customization/sub --jq .sub_claim_prefix
```

Upload `github-release.yaml`, name the stack `filesacross-github`, and enter that text followed by `:environment:production`.

- **Creates:** a connection to GitHub, one role, and one command. The role can add a package, run that command, and read its result. No AWS key is stored in GitHub.
- An AWS account can have only one connection to GitHub. If the stack says that it already exists, stop and ask first.
- **To undo:** delete the stack.

Then add two **environment secrets** to `production` in GitHub. They are not passwords, but they hold your account number, and the release log is public:

| Secret             | Value, from the Outputs of the stacks    |
| ------------------ | ---------------------------------------- |
| `AWS_RELEASE_ROLE` | `ReleaseRoleArn` of `filesacross-github` |
| `RELEASES_BUCKET`  | `ReleasesBucket` of `filesacross-server` |

### 7. The first release

In GitHub, **Actions**, **Release**, **Run workflow**, on `main`. It runs every check, builds the package, and then waits for your approval. After that, open both addresses.

## What a release does

1. It checks the version, and refuses when another release or the weekly update is running.
2. It downloads the package, and lets Caddy check its new settings.
3. It updates the database with the role that may do so. The running server never has that password.
4. It switches to the new version and waits until both sites answer with exactly that version.
5. If they don't within 90 seconds, it switches back to the previous version and the workflow fails. The first release has nothing to go back to, so it stops everything.

Database changes stay when a release goes back. So **each database change must also work with the release before it**: add first, and remove only in a later release. A released change is never edited, and `./check.sh migrations` compares them with the last release.

The version is the number in `package.json` with the commit, such as `1.0.0-<commit>`. Both `/api/staff/status` and `/api/visitor/status` show the running one, and each successful release gets a tag with a `v` in front.

To go back by hand, or after a rebuild, run `sudo filesacross-release <version>` on the server with any version that was released before.

## Work on the server

There is no SSH. With the AWS command line and its Session Manager plugin:

```sh
aws ssm start-session --region ap-southeast-2 --document-name filesacross-administration \
  --target SERVER_ID --reason "why"
```

Everything typed and shown is kept in the log `/filesacross/administration`. The button "Connect" in the console uses AWS's own session instead, which is **not** logged that way.

| Question            | Command on the server                                                    |
| ------------------- | ------------------------------------------------------------------------ |
| What runs?          | `systemctl status filesacross caddy postgresql`                          |
| Which version?      | `readlink /opt/filesacross/current`                                      |
| What went wrong?    | `sudo tail /var/log/filesacross/release.log`, or `server.log`, `web.log` |
| When is the update? | `systemctl list-timers filesacross-updates`                              |

Security updates are installed on Sunday at 3:30 in Sydney. The server restarts when something was updated, which takes a minute or two. Caddy isn't part of that: a new version of it comes as a pull request, and needs `infra/server/packages.sh` and a rebuild.

## Rebuild the server

This gives a new, clean server with the same database, address and packages. The sites are off for about 15 minutes. It is also how changes in `infra/server/` reach the server.

1. Update the stack `filesacross-server` with `CreateServer` set to `no`. This deletes the server.
2. Update it again with `CreateServer` set to `yes`, the newest `ImageId`, and the `SetupCommit` you want.
3. When it is ready, run `sudo filesacross-release <version>` on it, with the version that ran before.

Change `ImageId` or `SetupCommit` only in this way. With a new image, AWS would otherwise build the second server while the first still holds the disk, and fail. A new commit alone would restart the server and change nothing else.

## What was tested, and what was not

Tested on a developer's computer, by `./check.sh`:

- The CloudFormation files with cfn-lint, and their promises in `tests/templates.test.mjs`: only ports 80 and 443, IMDSv2, encrypted disks, a kept database disk, narrow access.
- `Caddyfile` in the real Caddy: both sites, the security headers, invented visitor addresses, unknown hosts, and logs without tokens.
- `setup.sh`, the services and the release command on a throwaway Amazon Linux with the real PostgreSQL, Caddy and server: good, crashing, silent and interrupted releases, a second one at the same time, bad input, and a restart. AWS is replaced by a small stand-in there, and the processor is the computer's own, not always ARM.

**Not tested, because it needs AWS or the live addresses:**

- Creating the three stacks, and whether AWS accepts the access rights as written.
- Connecting, formatting and mounting the real database disk, and rebuilding the server.
- Real certificates, and opening the sites from the internet.
- The release workflow, GitHub's access to AWS, and the real AWS command.
- Session Manager, the logs in CloudWatch, and the extra memory (zram).
- The weekly update.
- Whether 2 GB is enough under load.

Certificates and their keys are stored on the server's encrypted system disk, because Caddy needs them there. Passwords are not: they are read from Parameter Store at each start and stay in memory.

Backups are not here yet. **Until they are, losing the database disk loses the data**, so no real information may be stored.
