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

Each needs its own random value of 32 to 128 letters and digits, for example from `openssl rand -hex 24`. Don't keep a copy anywhere else: they can be [replaced at any time](#replace-a-database-password).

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
- **To undo:** delete the stack `filesacross-github` first if it exists, because it uses this one. Write down `DataDiskId` from the **Outputs**, then delete this stack. The database disk, the store and the logs stay on purpose, and are charged until you delete them by hand.
- **To create it again with the same data:** enter that disk as `ExistingDataDisk` and set `CreateLogs` to `no` while the four logs still exist. Then do step 6 again, because the store is a new one.

The server prepares itself in about 10 minutes and then reports to CloudFormation, so `CREATE_COMPLETE` means that the set-up worked. If it fails, or says nothing for 45 minutes, AWS undoes the stack. To see the reason, create it again with **Preserve successfully provisioned resources**, open the server as in [Work on the server](#work-on-the-server), and read `/var/log/cloud-init-output.log`.

### 4. The web addresses

In Cloudflare, add an **A record** for `app` and one for `secure`. Both get the `PublicAddress` from the **Outputs** of the stack. Set both to **DNS only** (grey cloud). With the orange cloud, Cloudflare could read everything, and the server would see Cloudflare's address instead of the visitor's.

- **To undo:** delete the two records.
- The server gets its certificates by itself, after the first release. Every certificate appears in a public list, so the two names become public then. That can't be undone.

### 5. The approval in GitHub

Do this **before** step 6. In the repository's **Settings**, **Environments**, create `production`:

- **Required reviewers:** yourself. Leave "Prevent self-review" off, or you can't approve your own releases.
- **Allow administrators to bypass configured protection rules:** off.
- **Deployment branches and tags:** "Selected branches and tags", with the branch `main` and nothing else.

The release workflow refuses to run unless all three are set.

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

1. It checks the version, and refuses it when another release or the weekly update is running.
2. It downloads the package, and refuses it unless its SHA-256 is the one that the workflow built and showed before your approval. Then it lets Caddy check the new settings.
3. It updates the database with the role that may do so. The running server never has that password.
4. It switches to the new version and waits until the server answers with exactly that version, and both sites show its pages through Caddy. Before there is a certificate, Caddy must at least send visitors on to HTTPS.
5. If they don't within 90 seconds, it switches back to the previous version and the workflow fails. The first release has nothing to go back to, so it stops everything. A release that was cut off, for example by a power failure, is undone at the next start of the server or the next release.

Database changes stay when a release goes back. So **each database change must also work with the release before it**: add first, and remove only in a later release. A released change is never edited, and `./check.sh migrations` compares them with every version whose changes may have run, also when that release failed afterwards. The workflow marks those with a tag such as `database-v1.0.0-<commit>`, just before it sends the release to the server.

The version is the number in `package.json` with the commit, such as `1.0.0-<commit>`. Only the server itself can see which one runs: the web proxy removes it from the answers. Each successful release gets a tag with a `v` in front.

To go back by hand, or after a rebuild, run `sudo filesacross-release <version>` on the server. It remembers the SHA-256 of every version that was installed on this database. For another one, add it after the version. It is in the summary of that version's workflow run.

This accepts the last release and the one before it. Anything older may not work with the database as it is now, so it needs `sudo filesacross-release --older <version>`. Do that only when you know that the later database changes don't matter to it.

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

### Replace a database password

1. Change the value in Parameter Store.
2. On the server, run `sudo filesacross-release <version>` with the version that runs already. It gives PostgreSQL both passwords, restarts the server and checks it. The sites are off for some seconds.

Every start of the server does the same with the new values, so a restart or a release in between does no harm.

### Security updates

Security updates are installed on Sunday at 3:30 in Sydney. The server restarts when something was updated, which takes a minute or two. Caddy isn't part of that: a new version of it comes as a pull request, and needs `infra/server/packages.sh` and a rebuild.

## Rebuild the server

This gives a new, clean server with the same database, address and packages. The sites are off for about 15 minutes. It is also how changes in `infra/server/` reach the server.

1. On the server, note the version with `readlink /opt/filesacross/current`. Then stop everything that uses the database disk, and disconnect it. AWS would otherwise pull it away from a running database:

   ```sh
   sudo systemctl stop filesacross-updates.timer filesacross caddy postgresql && sudo umount /data
   ```

2. Update the stack `filesacross-server` with `CreateServer` set to `no`. This deletes the server.
3. Update it again with `CreateServer` set to `yes`, the newest `ImageId`, and the `SetupCommit` you want.
4. When the update is complete, run `sudo filesacross-release <version>` on it, with the version that ran before.

Change `ImageId`, `SetupCommit`, `StaffHost` or `VisitorHost` only in this way. With a new image, AWS would otherwise build the second server while the first still holds the disk, and fail. The other three would restart the server and change nothing else, because it reads them only when it is new.

## Make the database disk larger

It can never shrink again. Update the stack with a larger `DataDiskSize`, wait until AWS shows the new size, then run `sudo xfs_growfs /data` on the server. A rebuild does that by itself.

## What was tested, and what was not

Tested on a developer's computer, by `./check.sh`:

- The CloudFormation files with cfn-lint, and their promises in `tests/templates.test.mjs`: only ports 80 and 443, IMDSv2, encrypted disks, a kept database disk, narrow access.
- `Caddyfile` in the real Caddy: both sites, the security headers, invented visitor addresses, unknown hosts, limits for size and slow visitors, compression, and logs without tokens or whole addresses.
- `setup.sh`, the services and the release command on a throwaway Amazon Linux with the real PostgreSQL, Caddy and server: good, crashing, silent, half-working and interrupted releases, a wrong package, bad input, older versions, replaced passwords, a restart and a power failure. AWS is replaced by a small stand-in there, the certificates are invented, and the processor is the computer's own, not always ARM.
- That the server, Caddy and the database can't reach the address which gives out the server's AWS access.
- The weekly update with stand-ins for the package manager and the restart.
- The waiting step of the release workflow, and the check of the approval, with invented answers.

**Not tested, because it needs AWS or the live addresses:**

- Creating the three stacks, the report of the set-up to CloudFormation, and whether AWS accepts the access rights as written.
- Connecting, formatting and mounting the real database disk, making it larger, connecting a kept one, and rebuilding the server.
- Real certificates, and opening the sites from the internet.
- The release workflow as a whole, GitHub's access to AWS, and the real AWS command.
- Session Manager, the logs in CloudWatch, and the extra memory (zram).
- A real weekly update with its restart.
- Whether 2 GB is enough under load.

Certificates and their keys are stored on the server's encrypted system disk, because Caddy needs them there. Passwords are not: they are read from Parameter Store at each start and stay in memory.

Backups are not here yet. **Until they are, losing the database disk loses the data**, so no real information may be stored.
