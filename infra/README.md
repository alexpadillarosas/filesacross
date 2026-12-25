# Servers and releases

Everything that runs FilesAcross on AWS. One small server in Sydney holds the web proxy (Caddy), the Java server and PostgreSQL.

**Nothing here has been applied or tested on AWS yet.** See [what was tested](#what-was-tested-and-what-was-not).

| File                       | What it is                                                                                       |
| -------------------------- | ------------------------------------------------------------------------------------------------ |
| `budget.yaml`              | Step 1: an email when spending gets near a limit                                                 |
| `backup.yaml`              | Step 3: the store of the encrypted backups, its key, and the server's rights there               |
| `server.yaml`              | Step 4: network, server, disks, address, logs and the store of release packages                  |
| `github-release.yaml`      | Step 7: lets GitHub install a release, and nothing else                                          |
| `email.yaml`               | Step 9: emails from our domain, and what happened to them                                        |
| `server/`                  | What the server runs: set-up, services, and the commands for releases, backups and switching off |
| `caddy/Caddyfile`          | The web proxy: HTTPS, security headers, visitor address, logs                                    |
| `database/create-roles.sh` | The three database roles                                                                         |
| `tests/`                   | The checks. Run them with `./check.sh infra migrations proxy release backup`                     |

## Set it up

Do the steps in this order. Each one says what it creates, and what can't be undone. The five files are uploaded in the AWS console under **CloudFormation**, **Create stack**, **With new resources**, always in the region **Asia Pacific (Sydney), ap-southeast-2**. Before anything is created, the console lists it.

Never put an account number, a password or a price in this repository. It is public.

### 1. Spending alert

Upload `budget.yaml`, name the stack `filesacross-budget`, and enter the amount in US dollars and your email address.

- **Creates:** one budget with alerts at 50% and 90% of the amount, and when AWS expects to pass it.
- **To undo:** delete the stack.
- It warns. It doesn't stop anything, and AWS updates the numbers only a few times a day.

### 2. The passwords

In **Systems Manager**, **Parameter Store**, create three parameters of the type **SecureString**, with the standard tier and the key that AWS proposes:

- `/filesacross/production/db-password`
- `/filesacross/production/migration-db-password`
- `/filesacross/production/backup-passphrase`

Each needs its own random value of 32 to 128 letters and digits, for example from `openssl rand -hex 24`. Don't keep a copy of the first two anywhere else: they can be [replaced at any time](#replace-a-database-password).

**The passphrase of the backups is different. Save it in your password manager too, before you go on.** Without it no backup can ever be read again, by anybody, and it can't be replaced later.

- **Creates:** three stored values.
- **To undo:** delete them. Never delete the passphrase while you may still need a backup.

### 3. The store of the backups

Upload `backup.yaml` and name the stack `filesacross-backup`. It has no parameters.

- **Creates:** a private store that keeps older versions, a key that only the backups use, and the rights of the server there. The key costs money each month from here on, and so do the backups.
- **Can't be undone:** nothing yet. Later, deleting the key makes every backup unreadable. AWS waits 30 days before it really does that.
- **To undo:** delete the stack `filesacross-server` first, because it uses this one. The store and the key stay on purpose, and are charged until you delete them by hand.
- **Never delete this stack while you may still need a backup.** A new stack makes a new, empty store. It never uses the one that was kept, so the server could no longer restore from the old backups.

### 4. The server

Find the newest Amazon Linux image for this kind of server. In **Parameter Store**, **Public parameters**, choose `ami-amazon-linux-latest` and copy the value of `al2023-ami-kernel-default-arm64`. It starts with `ami-`.

Upload `server.yaml`, name the stack `filesacross-server`, and enter:

| Parameter                  | Value                                              |
| -------------------------- | -------------------------------------------------- |
| `StaffHost`, `VisitorHost` | `app.filesacross.com` and `secure.filesacross.com` |
| `SendingAddress`           | `no-reply@filesacross.com`                         |
| `GitHubRepository`         | The name of this repository, as owner/name         |
| `SetupCommit`              | The full commit on `main` that you want to use     |
| `ImageId`                  | The value that you copied                          |
| The others                 | Leave them as they are                             |

- **Creates:** a network, a server, an encrypted system disk, an encrypted database disk, a fixed address, a store for release packages, four logs that keep 90 days, a key for the authenticator apps, and the server's own access rights. **From here on it costs money**, also while the server is switched off: the disks, the address and the key are still charged.
- **Can't be undone:** the database disk can grow but never shrink. Deleting the database disk or a stored password loses it. **Never delete the key `FilesAcross authenticator apps` in KMS:** without it nobody can sign in, until each account is [set up again](#create-or-reset-the-super-admin).
- **To undo:** delete the stacks `filesacross-email` and `filesacross-github` first if they exist, because they use this one. Write down `DataDiskId` from the **Outputs**, then delete this stack. The database disk, the store, the key and the logs stay on purpose, and are charged until you delete them by hand.
- **To create it again with the same data:** enter that disk as `ExistingDataDisk` and set `CreateLogs` to `no` while the four logs still exist. Then do steps 7 and 9 again, because the store and the server's rights are new. The key is a new one too, so [reset the Super Admin](#create-or-reset-the-super-admin).

The server prepares itself in about 15 minutes and then reports to CloudFormation, so `CREATE_COMPLETE` means that the set-up worked. If it fails, or says nothing for 45 minutes, AWS undoes the stack. To see the reason, create it again with **Preserve successfully provisioned resources**, open the server as in [Work on the server](#work-on-the-server), and read `/var/log/cloud-init-output.log`.

The first backup starts at the end of that, and nobody waits for it. So wait some minutes, longer with a large database, then open the server and run `sudo filesacross-backup --list`. It must show a full backup. A problem with the backups doesn't stop the set-up, so this is the only place where you see it.

### 5. The web addresses

In Cloudflare, add an **A record** for `app` and one for `secure`. Both get the `PublicAddress` from the **Outputs** of the stack. Set both to **DNS only** (grey cloud). With the orange cloud, Cloudflare could read everything, and the server would see Cloudflare's address instead of the visitor's.

- **To undo:** delete the two records.
- The server gets its certificates by itself, after the first release. Every certificate appears in a public list, so the two names become public then. That can't be undone.

### 6. The approval in GitHub

Do this **before** step 7. In the repository's **Settings**, **Environments**, create `production`:

- **Required reviewers:** yourself. Leave "Prevent self-review" off, or you can't approve your own releases.
- **Allow administrators to bypass configured protection rules:** off.
- **Deployment branches and tags:** "Selected branches and tags", with the branch `main` and nothing else.

The release workflow refuses to run unless all three are set.

### 7. GitHub's access to AWS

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

### 8. The first release

In GitHub, **Actions**, **Release**, **Run workflow**, on `main`. It runs every check, builds the package, and then waits for your approval. After that, open both addresses.

Then [create the Super Admin](#create-or-reset-the-super-admin).

### 9. Emails

Until this step is done, invitations can't be sent. The server tries each email for about 9 hours and then shows that it could not be sent. So invite nobody before this.

**Read this first.** Checked against the pages of AWS on 25 December 2026. Look again before you start, because AWS changes its terms.

- **Costs:** Amazon SES charges a small amount for each email. The plan **Essentials**, which new accounts get, has no fixed monthly fee. **Never choose Pro, Enterprise, dedicated IP addresses, Mail Manager, Virtual Deliverability Manager or Global Endpoints.** Each has a fee of its own, some every month even when nothing is sent, and an upgrade starts at once. The events and the queue are charged by use, which is next to nothing for this few emails.
- **Credits:** SES has no free number of emails any more on its price page. If your AWS account has credits, they also pay for SES. See **Billing**, **Credits**, for the amount and the last day. Nothing in this step uses them up faster or ends them. If the account is on the free plan of AWS, look first whether SES is included in it, and don't upgrade the account only because a page offers it.
- **Can't be undone:** an email that was sent. A request for production access can't be changed while AWS looks at it. When many emails come back or are marked as spam, AWS can stop all sending, so invite only people who expect it.
- **Everything else can be undone** by deleting the stack and the DNS records.

**A. Ask AWS where the data stays.** No page of AWS that we found answers this. In the AWS console, **Support**, **Create case**, choose **Account and billing**. That needs no paid support plan, and don't buy one for this. Ask:

> We send with Amazon SES in Asia Pacific (Sydney) only, without Global Endpoints. Does all message data stay in Australia until SES hands the message to the recipient's mail server? This includes the content, subject, recipient addresses, delivery events, logs, the suppression lists, and the content that is scanned for spam and viruses. If anything is stored or processed elsewhere, please say what, where and for how long.

Keep the written answer in a private place. **Until AWS has confirmed it, invite only yourself or invented people.** Once SES has handed an email over, the provider of the recipient decides where it is stored. That is the reason why our emails hold no information about patients.

**B. Create the stack.** Don't use the button **Get started** of Amazon SES. It creates the domain by itself, and this stack would then fail.

Upload `email.yaml` and name the stack `filesacross-email`. It has no parameters.

- **Creates:** our domain in SES, a queue for reports about sent emails, a rule that fills it, and the server's right to send from addresses at `filesacross.com`. The server itself uses only the one of step 4.
- **To undo:** delete the stack. Do that before you delete `filesacross-server`.

**C. Add the DNS records.** The **Outputs** of the stack show three names and three targets. In Cloudflare, **DNS**, add three **CNAME** records with them, each set to **DNS only** (grey cloud). Cloudflare adds `filesacross.com` to the name by itself, so check that it isn't there twice.

Then look for a **TXT** record with the name `_dmarc`. If there is none, add one with the content `v=DMARC1; p=none`. If there is one, leave it as it is. Don't change any **MX** record: those are for the emails that you receive.

In **Amazon SES**, **Identities**, `filesacross.com` must become **Verified**. Mostly that takes minutes, and at most 72 hours.

- **To undo:** delete the records. Emails then stop.

**D. Ask for production access.** A new account can send only to checked addresses, and 200 emails a day. Do this only after C, because AWS decides faster when the domain is verified. In **Amazon SES**, check that the region is **Sydney**, then **Account dashboard**, **View Get set up page**, **Request production access**:

| Question            | Answer                                                                                          |
| ------------------- | ----------------------------------------------------------------------------------------------- |
| Mail type           | **Transactional**                                                                               |
| Website URL         | `https://filesacross.com`. It must show what the product is, because AWS looks at it            |
| Additional contacts | Your own address                                                                                |
| Acknowledgement     | Tick it only if it is true: you invite only people who expect it, and you look at returned ones |

AWS answers within 96 hours, and may first ask more by email. If so, say that each email is an invitation or a message about somebody's own account, that nothing is advertising, and that returned emails are shown to the person who sent them. If AWS refuses, nothing is lost: answer in the same case with what was missing.

**E. Try it.** AWS has addresses that only pretend. Create an invented practice and invite `success@simulator.amazonses.com` and `bounce@simulator.amazonses.com`. After about two minutes the first one must be shown as delivered, and the second one as returned. `complaint@simulator.amazonses.com` must be shown as marked as spam. Then invite an address of your own, open the link, and look at the email: it must not be in the spam folder. Cancel the invented invitations.

When an email isn't sent, `journalctl -t email-one` on the server shows the name of the problem.

## What a release does

1. It checks the version, and refuses it when another release or the weekly update is running.
2. It downloads the package, and refuses it unless its SHA-256 is the one that the workflow built and showed before your approval. Then it lets Caddy check the new settings.
3. It updates the database with the role that may do so. The running server never has that password.
4. It switches to the new version and waits until the server answers with exactly that version, and both sites show its pages through Caddy. Before there is a certificate, Caddy must at least send visitors on to HTTPS.
5. If they don't within 90 seconds, it switches back to the previous version and the workflow fails. The first release has nothing to go back to, so it stops everything. A release that was cut off, for example by a power failure, is undone at the next start of the server or the next release.

Database changes stay when a release goes back. So **each database change must also work with the release before it**: add first, and remove only in a later release. `V1` to `V11` don't all do this, because they are part of the first release: a server from before them must never be installed. A released change is never edited, and `./check.sh migrations` compares them with every version whose changes may have run, also when that release failed afterwards. The workflow marks those with a tag such as `database-v1.0.0-<commit>`, just before it sends the release to the server.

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
| Which backups?      | `sudo filesacross-backup --list`                                         |

### Create or reset the Super Admin

Only this command on the server can do it. No page of the website can.

```sh
sudo filesacross-account
```

It asks for the email address and shows a link that works once, for 30 minutes. Open it in your own browser at once, scan the QR code with an authenticator app, and choose a password. Then save the ten recovery codes, which are shown only once. Keep them in a password manager or on paper, not only on the phone.

- **When only the phone is lost:** choose **I lost my phone: use a recovery code** on the sign-in page. It needs no command. The old app, all remembered computers and all other sessions stop at once. Then connect a new app and save the new codes.
- **When a computer is lost:** sign in on another one, choose **Account security**, then **Forget all my computers**. Every computer then needs a code again, and all other sessions end. If the recovery codes were on it, make new ones on the same page.
- **The last way, when the password is lost, or the phone and all recovery codes:** `sudo filesacross-account --reset`. The old password, the old authenticator app, the recovery codes, all remembered computers, all sessions and a lock end immediately, and it shows a new link. The email address stays.
- **The link is a secret until it is used.** The log `/filesacross/administration` keeps everything that the terminal shows, so it keeps the link and the email address too. Whoever can read that log could use the link before you. Use it at once. If it says that it can't be used although you never opened it, run the command with `--reset` immediately.
- After 5 wrong tries in a row, signing in stays closed for 15 minutes, also with the right details.

The secret of the authenticator app is encrypted with its own key in AWS KMS. The Java server has no way to AWS, so it asks a small program on the same server, which can only do that: `filesacross-kms.socket`. The link in an email that still waits is encrypted with the same key. If AWS KMS can't be reached, nobody can sign in, but whoever is signed in stays so. `journalctl -t kms-one` shows why.

### When an email comes back

The list of people shows it beside the name:

- **"No such mailbox":** correct the address there and send it again.
- **"Came back":** the address may be right. The mailbox may be full, or its provider refused the email. Or Amazon SES blocks the address, because an earlier email to it came back or was marked as spam, and then returns every later one at once. When the mailbox exists and accepts emails now, remove the address in **Amazon SES**, **Suppression list**, and then send again.
- **"Marked as spam":** talk to the person before you send another one. Too many of these, and AWS stops all sending.
- **"Could not be sent":** Amazon SES refused this one email, or could not be reached for about 9 hours. `journalctl -t email-one` on the server shows the name of the problem.

A report can get lost: AWS doesn't promise every one. "Sent" therefore proves neither that an email arrived nor that it didn't.

### Replace a database password

1. Change the value in Parameter Store.
2. On the server, run `sudo filesacross-release <version>` with the version that runs already. It gives PostgreSQL both passwords, restarts the server and checks it. The sites are off for some seconds.

Every start of the server does the same with the new values, so a restart or a release in between does no harm.

### Security updates

Security updates are installed on Sunday at 3:30 in Sydney. The server restarts when something was updated, which takes a minute or two. Caddy isn't part of that: a new version of it comes as a pull request, and needs `infra/server/packages.sh` and a rebuild. pgBackRest isn't either, and nothing reports a new version of it: look at its release page now and then.

## Backups

pgBackRest makes a full copy of the database each week and a copy of the changes on the other days, at 1:30 in Sydney. In between, PostgreSQL hands over every change within about a minute. Everything is encrypted on the server first, and then again by AWS.

- **Any moment of the last 14 days** can be restored. A full copy goes when the next one is 14 days old.
- **Deleted data is gone from the backups within 30 days.** PostgreSQL leaves the text of deleted rows in its files, so before each full copy every table is written again without it. For that, each table is locked for a moment at night, and visitors wait that long. When a table is in use for more than 10 seconds, there is still a backup, and the next day makes a full copy again. pgBackRest deletes the last backup that holds it after 22 days at most, and the store removes that for good about 5 days later. This needs the daily backup to work. While the server is off, nothing gets older.
- **The server can't delete a backup for good**, and can't change the rules of the store. What it deletes or replaces stays there for 4 more days.
- If the store can't be reached, the database keeps running, keeps the changes on its disk, and sends them later. Above 5 GB of them, which takes days, it gives the changes up, and no moment in between can be restored. The next backup closes that gap. `journalctl | grep -E "GIVEN UP|dropped"` on the server shows it. A database of more than 5 GB could also reach this limit when its tables are written again: raise `archive-push-queue-max` before that.

**Nobody is told yet when a backup fails.** Until the alerts are built, look at `sudo filesacross-backup --list` and at `backup: FAILED` in the log `/filesacross/release`.

`sudo filesacross-backup` makes one at once.

### Restore the database

The command replaces the database only when the restored one is complete, so a wrong passphrase or an interruption changes nothing. The disk needs room for both, and for a third one when you restore again before `--open`. **Never restore on a second server while the first one still runs with the same backups.**

After the loss of the database disk, the server first needs a new empty disk. The stack still points to the lost one, so building the server again isn't enough:

1. Update the stack `filesacross-server` with `CreateServer` set to `no`.
2. Look at `ExistingDataDisk` in the parameters of the stack.
   - **It is empty:** the stack made the lost disk itself, and doesn't make a second one. In the AWS console, **EC2**, **Volumes**, **Create volume**: type `gp3`, the size of the old disk, zone `ap-southeast-2a`, encrypted, and no snapshot. Copy its ID, which starts with `vol-`.
   - **It has an ID:** nothing to create here.
3. Update the stack again: `CreateServer` set to `yes`, the newest `ImageId`, and as `ExistingDataDisk` the new ID. If it had the ID of the lost disk, make it empty instead, and the stack creates a new one. Check in **Outputs** that `DataDiskId` is not the lost disk.

The first backup of this new, empty database fails, because it doesn't fit the backups. That is right. Then:

1. Stop everything: `sudo systemctl stop caddy filesacross postgresql`
2. Restore, as it was last or as it was at one moment:

   ```sh
   sudo filesacross-restore
   sudo filesacross-restore --to "2026-12-24 15:30:00 +1100"
   ```

   A session closes after 20 minutes without typing, and that stops the restore. For a large database, start it apart from the session, with the same options, and follow it in the log:

   ```sh
   sudo systemd-run --unit=filesacross-restore --collect filesacross-restore
   sudo tail -f /var/log/filesacross/release.log
   ```

   It ends with `RESTORED` or `FAILED`. No backup is made meanwhile.

3. The database runs now, but **jobs, email and visitors stay off**, also after a restart. Look at the data with `sudo runuser -u postgres -- psql filesacross`. For another moment, stop PostgreSQL and do step 2 again. The database from before is still in `/data/postgresql.before-restore`.
4. Open it: `sudo filesacross-restore --open`. This deletes the database from before and makes a new full copy. On a new server, install the release next, with its version and SHA-256 from the summary of its workflow run. **It must be the version that ran last, or a newer one.** The list of installed versions was on the lost disk, so the server can't refuse one that is too old for the database.

Two more cases:

- **After an earlier restore, to reach what it left out:** add `--timeline 1` and `--to`. The first database is timeline 1, and each opened restore adds one.
- **When somebody deleted or damaged the backups**, up to 4 days ago: add `--backups-as-of` with a moment before that, written as for `--to`.

### Before real patients use the system

- What must happen before a restored system is opened again, such as ending sessions and repeating later deletions, isn't built yet. **Don't open such a system until it is.**
- **Alerts for failed backups must exist.** Backups that somebody deleted can be brought back for only 4 days, and nobody would notice in time.
- **The server must not stay off for more than a few days.** While it is off no backup gets older, so deleted data would stay in them for more than 30 days.

## Switch the server off and on

While nobody tests, the server can be off. The disks, the address, the key and the stores are still charged. Write the monthly cost in a private place, never here.

- **Off:** on the server, run `sudo filesacross-switch off`. It makes a backup, stops everything in order, and then the server itself. AWS shows it as "Stopped".
- **On:** in the AWS console, **EC2**, **Instances**, select `filesacross`, **Instance state**, **Start instance**. Or:

  ```sh
  aws ec2 start-instances --region ap-southeast-2 --instance-ids SERVER_ID
  ```

  Everything starts by itself. Then run `sudo filesacross-switch on` on the server. It checks that the same release and the same database are there, and that the release answers. A difference is reported once. A missed backup or security update runs right after the start, so the server may restart once.

Don't choose "Terminate": that deletes the server. The database disk would stay, and you would have to rebuild.

## Rebuild the server

This gives a new, clean server with the same database, address and packages. The sites are off for about 15 minutes. It is also how changes in `infra/server/` reach the server.

1. On the server, note the version with `readlink /opt/filesacross/current`. Then stop everything that uses the database disk, and disconnect it. AWS would otherwise pull it away from a running database:

   ```sh
   sudo systemctl stop filesacross-updates.timer filesacross-backup.timer filesacross caddy postgresql && sudo umount /data
   ```

2. Update the stack `filesacross-server` with `CreateServer` set to `no`. This deletes the server.
3. Update it again with `CreateServer` set to `yes`, the newest `ImageId`, and the `SetupCommit` you want.
4. When the update is complete, run `sudo filesacross-release <version>` on it, with the version that ran before.

Change `ImageId`, `SetupCommit`, `StaffHost`, `VisitorHost` or `SendingAddress` only in this way. With a new image, AWS would otherwise build the second server while the first still holds the disk, and fail. The others would restart the server and change nothing else, because it reads them only when it is new. No other stack has to change with `SendingAddress`.

## Make the database disk larger

It can never shrink again. Update the stack with a larger `DataDiskSize`, wait until AWS shows the new size, then run `sudo xfs_growfs /data` on the server. A rebuild does that by itself.

## What was tested, and what was not

Tested on a developer's computer, by `./check.sh`:

- The CloudFormation files with cfn-lint, and their promises in `tests/templates.test.mjs`: only ports 80 and 443, IMDSv2, encrypted disks, a kept database disk, narrow access.
- `Caddyfile` in the real Caddy: both sites, the security headers, invented visitor addresses, unknown hosts, limits for size and slow visitors, compression, and logs without tokens or whole addresses.
- `setup.sh`, the services and the release command on a throwaway Amazon Linux with the real PostgreSQL, Caddy and server: good, crashing, silent, half-working and interrupted releases, a wrong package, bad input, older versions, replaced passwords, a restart and a power failure. AWS is replaced by small stand-ins there, the certificates are invented, and the processor is the computer's own, not always ARM.
- The command for the Super Admin with the real package: set-up, sign-in, a remembered computer, a recovery code with a new app, and reset, and that the link, email address, passwords, codes and tokens are in no log of the server. The key in AWS KMS is replaced by a small stand-in there. One sign-in also goes through the real AWS command, with a stand-in for the service behind it.
- Emails with the real package and the real AWS command of Amazon Linux: an invitation goes from the server through `filesacross-email.socket` to stand-ins for Amazon SES and SQS on the same computer, its link works, and a returned email is shown beside the name. Also refused questions, every kind of character, warnings of the command, a service that refuses or doesn't answer, and that addresses and links are in no argument, on no disk and in no log.
- That the server, Caddy and the database can't reach the address which gives out the server's AWS access.
- Backups with the real pgBackRest and PostgreSQL: restoring on a new server and to one moment, a wrong passphrase, deleted backups, a store that can't be reached, switching off and on, and the search of the Directory after a restore. MinIO takes the place of S3 there, and applies the server's rights from `backup.yaml`.
- The weekly update with stand-ins for the package manager and the restart.
- The waiting step of the release workflow, and the check of the approval, with invented answers.

**Not tested, because it needs AWS or the live addresses:**

- Creating the five stacks, the report of the set-up to CloudFormation, and whether AWS accepts the access rights as written.
- Connecting, formatting and mounting the real database disk, making it larger, connecting a kept one, and rebuilding the server.
- Real certificates, and opening the sites from the internet.
- The release workflow as a whole, GitHub's access to AWS, and the real AWS command for the package, the passwords and Session Manager. For emails, their reports and the key it was tested, but only with stand-ins for the services.
- Backups in the real S3: the key, the rules that remove old versions, and whether AWS accepts the rights in the same way. How long building pgBackRest takes on the small ARM server.
- That old backups really disappear after their time, both what pgBackRest deletes and what S3 removes.
- How fast the small server sends many changes, for example after all tables were written again.
- Starting backups again in a store where some of them were deleted or damaged. In the test the store was empty by then.
- Replacing a lost database disk.
- Switching the real server off and on, and what it costs while it is off.
- **AWS KMS:** that AWS itself encrypts and decrypts the secrets of the authenticator apps, that it accepts the right as written, and how long a sign-in takes with it on the small server.
- **Emails:** that SES sends at all and accepts the email as the server writes it, that AWS accepts the rights as written, the DNS records, and whether emails land in the inbox. Also that the events really reach the queue in the form that the server reads, with the reason why an email came back and with complaints, and that an automatic "out of the office" is left out. AWS doesn't say where all message data is stored: see step 9.
- Session Manager, the logs in CloudWatch, and the extra memory (zram).
- A real weekly update with its restart.
- Whether 2 GB is enough under load.

Certificates and their keys are stored on the server's encrypted system disk, because Caddy needs them there. Database passwords are not: they are read from Parameter Store at each start and stay in memory.

Backups were never tried on AWS. **Until a restore has worked there, no real information may be stored.**
