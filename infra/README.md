# Servers and releases

Everything that runs FilesAcross on AWS. One small server in Sydney holds the web proxy (Caddy), the Java server and PostgreSQL.

**Nothing here has been applied or tested on AWS yet.** See [what was tested](#what-was-tested-and-what-was-not).

| File                       | What it is                                                                                       |
| -------------------------- | ------------------------------------------------------------------------------------------------ |
| `budget.yaml`              | Step 1: an email when spending gets near a limit                                                 |
| `backup.yaml`              | Step 3: the store of the encrypted backups, its key, and the server's rights there               |
| `evidence.yaml`            | Step 3: the store of the signed forms, its key, and the server's rights there                    |
| `changes.yaml`             | Step 3: the log of changes that a restore must not undo, and the server's right to add to it     |
| `records.yaml`             | Later: [the store of the files that practices send](#before-practices-send-files)                |
| `server.yaml`              | Step 4: network, server, disks, address, logs and the store of release packages                  |
| `github-release.yaml`      | Step 7: lets GitHub install a release, and nothing else                                          |
| `email.yaml`               | Step 9: emails from our domain, and what happened to them                                        |
| `website.yaml`             | Step 10: the public website, apart from the server                                               |
| `old-domain.json`          | Step 11: the forwarding of the old domain, and its records about email                           |
| `upload-test.yaml`         | A temporary test of uploads from a clinic: [its own guide](upload-test/README.md)                |
| `server/`                  | What the server runs: set-up, services, and the commands for releases, backups and switching off |
| `caddy/Caddyfile`          | The web proxy: HTTPS, security headers, visitor address, logs                                    |
| `database/create-roles.sh` | The four database roles                                                                          |
| `tests/`                   | The checks. Run them with `./check.sh infra migrations proxy upload release backup`              |

## Set it up

Do the steps in this order. Only step 10 can also be done earlier, straight after step 1, for the simple first page. Each step says what it creates, and what can't be undone. The files are uploaded in the AWS console under **CloudFormation**, **Create stack**, **With new resources**, in the region **Asia Pacific (Sydney), ap-southeast-2**, except the one of step 10. Before anything is created, the console lists it.

Never put an account number, a password or a price of ours in this repository. It is public.

### 1. Spending alert

Upload `budget.yaml`, name the stack `filesacross-budget`, and enter the amount in US dollars and your email address.

- **Creates:** one budget with alerts at 50% and 90% of the amount, and when AWS expects to pass it.
- **To undo:** delete the stack.
- It warns. It doesn't stop anything, and AWS updates the numbers only a few times a day.

### 2. The passwords and the key of the links

In **Systems Manager**, **Parameter Store**, create five parameters of the type **SecureString**, with the standard tier and the key that AWS proposes:

- `/filesacross/production/db-password`
- `/filesacross/production/migration-db-password`
- `/filesacross/production/disposal-db-password`
- `/filesacross/production/backup-passphrase`
- `/filesacross/production/link-key-1`

The first four each need its own random value of 32 to 128 letters and digits, for example from `openssl rand -hex 24`. Don't keep a copy of the first three anywhere else: they can be [replaced at any time](#replace-a-database-password).

**The passphrase of the backups is different. Save it in your password manager too, before you go on.** Without it no backup can ever be read again, by anybody, and it can't be replaced later.

**The key of the links** needs 43 to 128 random letters and digits, for example from `openssl rand -hex 32`. The server makes the link in each email to an old practice with it. Whoever has the key and a copy of the database can make every link that still works, so don't keep a copy anywhere else. It can be [replaced](#replace-the-key-of-the-links).

- **Creates:** five stored values.
- **To undo:** delete them. Never delete the passphrase while you may still need a backup.

### 3. The stores of the backups, of the signed forms and of the log of changes

**A. The backups.** Upload `backup.yaml` and name the stack `filesacross-backup`. It has no parameters.

- **Creates:** a private store that keeps older versions, a key that only the backups use, and the rights of the server there. The key costs money each month from here on, and so do the backups.
- **Can't be undone:** nothing yet. Later, deleting the key makes every backup unreadable. AWS waits 30 days before it really does that.
- **To undo:** delete the stack `filesacross-server` first, because it uses this one. The store and the key stay on purpose, and are charged until you delete them by hand.
- **Never delete this stack while you may still need a backup.** A new stack makes a new, empty store. It never uses the one that was kept, so the server could no longer restore from the old backups.

**B. The signed forms.** What a patient signed is stored here as one file, exactly as it was. Upload `evidence.yaml` and name the stack `filesacross-evidence`. It has no parameters.

- **Creates:** a private store that keeps older versions, a key that only this store uses, and the rights of the server there. The server can add a file, read it, lock it for 35 days and hide it. While a file is there, nobody can put another one in its place. The key costs money each month from here on, like the one of the backups. The files are small, so storing them costs next to nothing.
- **What the lock is for.** The server can't delete a file for good itself, but it can hide any file, and the store removes a hidden one for good after 28 days, unless it is locked. A hidden name can probably be used again for another file, which nobody has tried on AWS yet. The server locks the signed form of every request that was sent, within about an hour after sending. **A form that was signed and not sent yet has no lock.**
- **What the lock can't do.** Whoever takes over the server can hide a locked form and stop renewing its lock. After at most 35 days, it is gone for good. Nothing tells you except the log, so when `/var/log/filesacross/server.log` says `A signed form or a receipt wasn't locked`, find out why within that time. The ID of the file stands behind it.
- **Can't be undone: Object Lock.** It is switched on for this store and can never be switched off again, and neither can the older versions. It does nothing by itself, and costs nothing by itself. It only makes it possible to lock a file until a date. The server does that for 35 days at a time in the mode "Governance", and moves the date on when fewer than 28 days are left. So when a form may be deleted one day, its lock ends by itself at most 35 days after the server stopped renewing it. **Never choose the mode "Compliance" or a "Default retention" in the settings of the store.** A file in the mode "Compliance" can't be deleted before its date by anybody, also not by you or AWS, and it is charged until then.
- **Never delete the key `FilesAcross signed forms` in KMS.** Without it no signed form can be read again, also not a locked one. AWS waits 30 days before it really deletes a key.
- **To undo:** delete the stack `filesacross-server` first, because it uses this one. The store and the key stay on purpose, and are charged until you delete them by hand.
- **Never delete this stack once patients have signed.** A new stack makes a new, empty store, and the server would no longer find what was signed.

**C. The log of changes.** A backup that is restored would undo what happened after it: a request that staff withdrew would be open again, and a deleted note would be there again. So each such change is also written here, outside the database. Upload `changes.yaml` and name the stack `filesacross-changes`. It has no parameters.

- **Creates:** a private store that keeps older versions, and the right of the server there. The server can only add an entry. It can't read, change or remove one. An entry is one small file with the IDs of a practice and of what was changed, such as a request or a note, what kind of change it was, and when. It says nothing about a patient, and nothing of what a note said. Entries disappear after 60 days, which is longer than any backup. There is no key of its own, so this should cost very little. The price wasn't looked up.
- **Can't be undone:** nothing.
- **To undo:** delete the stack `filesacross-server` first, because it uses this one. The store stays on purpose, and is charged until you delete it by hand.
- **Never delete this stack while you may still need a backup.** Without the log, nobody knows what a restore brought back.

Looked up on 26 December 2026: [Object Lock](https://docs.aws.amazon.com/AmazonS3/latest/userguide/object-lock.html), [how to manage it](https://docs.aws.amazon.com/AmazonS3/latest/userguide/object-lock-managing.html), [adding a file only once](https://docs.aws.amazon.com/AmazonS3/latest/userguide/conditional-writes.html), [how a store demands that](https://docs.aws.amazon.com/AmazonS3/latest/userguide/conditional-writes-enforce.html), [the bucket in CloudFormation](https://docs.aws.amazon.com/AWSCloudFormation/latest/TemplateReference/aws-resource-s3-bucket.html) and [the command that adds a file](https://docs.aws.amazon.com/cli/latest/reference/s3api/put-object.html). Look again before you start, because AWS changes its terms.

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

If the [key of the links was replaced](#replace-the-key-of-the-links) once, enter its newest number as `LinkKeyVersion`, also when you create the stack again.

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

- **Creates:** our domain in SES, a queue for reports about sent emails, three rules that fill it, and the server's right to send from addresses at `filesacross.com`. The server itself uses only the one of step 4.
- **To undo:** delete the stack. Do that before you delete `filesacross-server`.

**Then look whether Amazon's own list is off.** Amazon keeps a list of addresses from which emails came back or that marked one as spam. It accepts later emails to them and never sends them. FilesAcross stops such an address itself, and a phone call can confirm it again, so our emails must pass over that list. The founder decides about this (D-87). It costs nothing. The other side is that emails to addresses that still don't work then count for AWS as returned. In **CloudShell**, in Sydney:

```sh
aws sesv2 get-configuration-set --configuration-set-name filesacross --query SuppressionOptions
```

It must show an empty list: `{ "SuppressedReasons": [] }`. AWS doesn't say whether the stack can set that. If it shows `null` or anything else, run this, and look again:

```sh
aws sesv2 put-configuration-set-suppression-options --configuration-set-name filesacross --suppressed-reasons
```

- **To undo:** the same command with `BOUNCE COMPLAINT` at its end.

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

### 10. The public website

`filesacross.com` has two websites in this repository. Only one is online at a time, and both use the same stack:

- **The simple first page:** what the product will do, that it isn't open yet, and a contact address. It can go online before steps 2 to 9. Once Story 3.3, which sends requests, is done, its command refuses, because the page says that nobody is asked for records yet.
- **The five pages:** they describe the finished version 1. The command that builds them for publishing refuses while a story behind one of their claims isn't done, the legal business name or how long something is kept is missing, or Privacy and Terms aren't accepted.

`www.filesacross.com` isn't part of this step. It stays without a page until the founder decides about it.

**First do [step 1](#1-spending-alert), also for the simple first page.** From this step on something can cost money, and only the alert tells you.

**Read this first.** Looked up on 25 December 2026. Prices are in US dollars. Look again before you start, because AWS changes its terms.

- **Costs of CloudFront:** each month, 1 TB of data and 10 million requests are free ([price page](https://aws.amazon.com/cloudfront/pricing/pay-as-you-go/)). These pages are some kilobytes, so normal visits stay far below that. Above it, visits are charged, also those of an attack. The alert of step 1 warns, but doesn't stop anything.
- **Don't choose the flat-rate plan Free, although a page may offer it.** It costs nothing and never charges more, but it allows only the ready-made headers of AWS. Our own strict ones need the plan Business, at $200 a month ([features](https://docs.aws.amazon.com/AmazonCloudFront/latest/DeveloperGuide/flat-rate-pricing-plan.html), [prices](https://aws.amazon.com/cloudfront/pricing/)).
- **Costs of the rest:** the certificate has no charge ([price page](https://aws.amazon.com/certificate-manager/pricing/)). The store in S3 is charged by size and by request, for less than a megabyte. We could not read its price, so look at the [calculator](https://calculator.aws/). The DNS records cost nothing extra in Cloudflare.
- **Can't be undone:**
  - The certificate appears in a public list, with the name `filesacross.com`.
  - Browsers that opened the website insist on HTTPS there for a year (`Strict-Transport-Security`). So the name must always have a valid certificate from then on.
  - What was online can have been copied, by search engines and by archives.
- **Check first:**
  - In Cloudflare, **DNS**, whether `filesacross.com` itself has an **A**, **AAAA** or **CNAME** record already. If there is one, find out what it is for.
  - Whether there are **CAA** records. If so, one must allow `amazon.com`, or AWS can't make the certificate.
  - That somebody reads the contact address every day.
  - The **TXT** record `_dmarc` of `filesacross.com`. It tells other mail servers what to do with an email that only pretends to come from us. See D below for what it should say.

**A. Create the stack.** In the AWS console, choose the region **US East (N. Virginia)**. CloudFront takes certificates only from there ([rule](https://docs.aws.amazon.com/AmazonCloudFront/latest/DeveloperGuide/cnames-and-https-requirements.html)). Nothing about patients is in this stack. Upload `website.yaml` and name it `filesacross-website`. It has no parameters. Tick that it may create access rights.

- **Creates:** a private store for the pages, a role that can list, add and delete files in that store and nothing else, a certificate, and the distribution of CloudFront. It keeps no log of the visitors.
- The stack waits for the certificate. Open **Certificate Manager** in the same region, then the certificate. It shows a CNAME name and a CNAME value. In Cloudflare, add that **CNAME** record, set to **DNS only** (grey cloud). Cloudflare adds `filesacross.com` to the name by itself, so check that it isn't there twice. Leave this record there for good, because AWS renews the certificate with it.
- **To undo:** remove the record of step C first, then empty the store, then delete the stack.

**B. Build and upload.** On your own computer, in the folder of this repository. The values stay out of the repository, because it is public:

```sh
# The simple first page, into target/website/publish-first
FILESACROSS_CONTACT_EMAIL='…' npm run website:first

# Or the five pages, into target/website/publish
FILESACROSS_CONTACT_EMAIL='…' FILESACROSS_LEGAL_NAME='…' \
  FILESACROSS_REQUEST_PERIOD='…' FILESACROSS_EMAIL_PERIOD='…' npm run website
```

The two periods are shown in Privacy, such as `7 years`: how long finished requests are kept, which must be the period that is set in the system (Story 6.16), and how long emails to the contact address are kept.

Both commands empty their folder first, also when they refuse. Both read the status of the stories from the private planning folder in `_bmad-output/`, or from the file in `FILESACROSS_SPRINT_STATUS`. When one refuses, it shows every reason. To accept Privacy and Terms, read them, and write the two codes that it shows into `website/accepted.json`. Each later change of these pages needs a new code, also of a link, and so does a change of the header or footer. Change the date on the page as well. If the command says **Not the usual file**, stop: it then didn't read the usual list of stories or your own yes. **Never upload `website/dist`:** it holds drafts.

Open the built pages once more and read them.

Then sign in for the upload. Never make a permanent access key for this. You need the AWS command line, version 2.32 or newer, and the sign-in that you use for the console ([explanation](https://docs.aws.amazon.com/cli/latest/userguide/cli-configure-sign-in.html)). `UploadRole` and `Bucket` are in the **Outputs** of the stack:

```sh
aws login --profile filesacross-owner --region us-east-1
aws configure set role_arn 'UPLOADROLE' --profile filesacross-upload
aws configure set source_profile filesacross-owner --profile filesacross-upload
aws configure set region us-east-1 --profile filesacross-upload
```

The profile `filesacross-owner` can do what you can do in the console, for up to 12 hours. The upload uses only `filesacross-upload`, whose rights end at this one store. A user without administrator rights also needs the ready-made policy `SignInLocalDevelopmentAccess`, and the right to use the role. AWS lets nobody use a role who signed in as the **root user**: then use the console, as described below.

First look at what would happen. `--dryrun` changes nothing:

```sh
aws s3 sync 'target/website/FOLDER/assets' 's3://BUCKET/assets' --profile filesacross-upload \
  --cache-control 'public, max-age=31536000, immutable' --dryrun
aws s3 sync 'target/website/FOLDER' 's3://BUCKET' --profile filesacross-upload \
  --exclude 'assets/*' --delete --cache-control 'public, max-age=300' --dryrun
```

It must name only pages and files in `assets/`, and this one store. Then run both again without `--dryrun`, in this order, and sign out with `aws logout --profile filesacross-owner`.

**Or in the console:** **S3**, the store, **Upload**. Add the folder `assets` and, under **Properties**, **Metadata**, the system-defined key `Cache-Control` with the value `public, max-age=31536000, immutable`. Then upload the pages in the same way, with `public, max-age=300`. Without this value, a change can take a day to be seen. Delete pages that no longer exist.

A change is visible after 5 minutes at most. To go back, build and upload the version before.

**C. Show it to everybody.** Open the `Target` from the **Outputs** first: it shows the website under its own address of CloudFront. Then, in Cloudflare, add a **CNAME** record with the name `@` and this target, set to **DNS only** (grey cloud).

- **To undo:** delete the record.
- Then open `https://filesacross.com` on a computer and a phone, and an address without a page, such as `https://filesacross.com/nothing`. With the five pages, type a reference: the browser must go to `secure.filesacross.com`.

**D. The record about false emails.** In Cloudflare, **DNS**, look at the **TXT** record `_dmarc` of `filesacross.com`. There must be exactly one. If there is none, add `v=DMARC1; p=none`, as in step 9. It only watches, so somebody can still send in our name, and the page **Received a request?** says that a sender can be faked.

Make it stricter in this order, and only when an email from **both** Amazon SES (step 9) and the mailbox of the contact address was shown to pass. Send one from each to a mailbox of another provider, and open its full headers: `dmarc=pass` must be there for both.

1. `v=DMARC1; p=quarantine`: what fails goes to the spam folder. Wait some weeks, and send both emails again.
2. `v=DMARC1; p=reject`: what fails is refused.

**Never choose `reject` before that.** Our own emails could then be refused, and nobody would tell you. **To undo:** put the earlier content back. Other servers can remember the old one for as long as the record's TTL says.

### 11. The old domain

`docsharevault.com` and `www.docsharevault.com` only forward to `https://filesacross.com`. Do this after step 10, or visitors land on nothing.

**Read this first.** Looked up on 25 December 2026.

- **Costs:** none beyond the yearly price of the domain itself. The Free plan of Cloudflare has 10 redirect rules for each domain ([limits](https://developers.cloudflare.com/rules/url-forwarding/)), and includes the certificate for both names ([Universal SSL](https://developers.cloudflare.com/ssl/edge-certificates/universal-ssl/)). Don't buy a plan for this.
- **Can't be undone:** browsers remember a permanent forwarding (301). Whoever opened the old address may be forwarded for a long time, also after you delete the rule.
- **Keep paying for the old domain.** If it ends, anybody can buy it, and then get its emails or imitate us.
- **Check first:**
  - **Whether any account uses an email address at `docsharevault.com`**, for example Cloudflare, AWS, GitHub or the seller of the domain. After this step such an address gets no more email, also no link to reset a password. Change it there first.
  - In Cloudflare, that the plan of `docsharevault.com` is **Free**, and which DNS records it has. Write them down before you replace them.

**A. The records.** In Cloudflare, choose `docsharevault.com`, then **DNS**. Remove every other A, AAAA, CNAME, MX and TXT record, and add these:

| Type | Name           | Content                                          | Also                                   |
| ---- | -------------- | ------------------------------------------------ | -------------------------------------- |
| AAAA | `@`            | `100::`                                          | **Proxied** (orange cloud)             |
| AAAA | `www`          | `100::`                                          | **Proxied** (orange cloud)             |
| MX   | `@`            | `.`                                              | Priority 0. It accepts no email        |
| TXT  | `@`            | `v=spf1 -all`                                    | No server may send for it              |
| TXT  | `_dmarc`       | `v=DMARC1; p=reject; sp=reject; adkim=s; aspf=s` | Others should refuse email in its name |
| TXT  | `*._domainkey` | `v=DKIM1; p=`                                    | No signature is valid                  |

`100::` leads nowhere. It is only there so that Cloudflare answers itself ([explanation](https://developers.cloudflare.com/dns/manage-dns-records/how-to/create-dns-records/)). Here the orange cloud is right, other than for `app` and `secure`: a redirect rule works only with it, and nothing private goes this way. The four records about email follow the [advice of the British government](https://www.gov.uk/guidance/protect-domains-that-dont-send-email) and [RFC 7505](https://www.rfc-editor.org/rfc/rfc7505). We found no page of Cloudflare that says whether it accepts the content `.` for MX. If it doesn't, leave that one out: the others already say that the domain sends nothing.

**B. The rule.** **Rules**, **Redirect Rules**, **Create rule**:

| Setting               | Value                     |
| --------------------- | ------------------------- |
| When                  | **All incoming requests** |
| Type                  | **Static**                |
| URL                   | `https://filesacross.com` |
| Status code           | **301**                   |
| Preserve query string | Off                       |

- **To undo:** delete the rule, then the records. See above for what stays.

**C. Try it.** Each of these must answer with `301` and `location: https://filesacross.com`:

```sh
curl -sI 'http://docsharevault.com'
curl -sI 'https://docsharevault.com/some/page?x=1'
curl -sI 'http://www.docsharevault.com/some/page'
curl -sI 'https://www.docsharevault.com'
```

The certificate for the old names can take some time after the records are new. `old-domain.json` holds the same records and rule for the tests. Nothing reads it on Cloudflare.

## What a release does

1. It checks the version, and refuses it when another release or the weekly update is running.
2. It downloads the package, and refuses it unless its SHA-256 is the one that the workflow built and showed before your approval. Then it lets Caddy check the new settings.
3. It updates the database with the role that may do so. The running server never has that password.
4. It switches to the new version and waits until the server answers with exactly that version, and both sites show its pages through Caddy. Before there is a certificate, Caddy must at least send visitors on to HTTPS.
5. If they don't within 90 seconds, it switches back to the previous version and the workflow fails. The first release has nothing to go back to, so it stops everything. A release that was cut off, for example by a power failure, is undone at the next start of the server or the next release.

Database changes stay when a release goes back. So **each database change must also work with the release before it**: add first, and remove only in a later release. `V1` to `V11` don't all do this, because they are part of the first release: a server from before them must never be installed. `V17` allows the release before it only for a while: **once somebody has signed a form, or an email about a changed file waits, that release can't go on**, because it knows neither. The same holds for `V18` **once somebody has shown a code for a patient's phone**, for `V19` **once somebody else has signed for a patient**, for `V20` **once an email about a request that closes soon waits**, and for `V22` **once somebody has recorded a check of a patient, or closed a request because they don't believe that the person is the patient**: the release before it doesn't end that check when the name or the date of birth is changed. The release before `V20` also stores no dates, so a request that it starts, signs or closes is never closed or deleted by itself. **After `V24` the release before it can't run at all**, because it stores codes in another way: it can't make or check one any more, and it doesn't know the visits of old practices. No release was ever installed before `V24`, so it comes with the first one, which has nothing to switch back to. If an older one runs after all, don't let step 5 switch back to it: write down the time before you install the release with `V24`, and if that release fails, stop the server with `sudo systemctl stop filesacross`. Then install a corrected newer release, or [restore the database](#restore-the-database) as it was at the time that you wrote down, and only then start the older one. From then on, repair such a problem with a newer release, and never go back by hand. A released change is never edited, and `./check.sh migrations` compares them with every version whose changes may have run, also when that release failed afterwards. The workflow marks those with a tag such as `database-v1.0.0-<commit>`, just before it sends the release to the server.

The version is the number in `package.json` with the commit, such as `1.0.0-<commit>`. Only the server itself can see which one runs: the web proxy removes it from the answers. Each successful release gets a tag with a `v` in front.

To go back by hand, or after a rebuild, run `sudo filesacross-release <version>` on the server. It remembers the SHA-256 of every version that was installed on this database. For another one, add it after the version. It is in the summary of that version's workflow run.

**Go back to a release from before `V36` only when no reminder waits.** This must be 0:

```
sudo runuser -u postgres -- psql filesacross -c "SELECT count(*) FROM core.email WHERE template = 'REQUEST_REMINDER' AND state = 'WAITING'"
```

The older one doesn't know the email that reminds an old practice. It sends none, puts each one that waits back every minute, and says so in the log each time. It also can't read what the email service says about reminders that have left. So when one comes back, or is marked as spam, that address isn't stopped until a newer release runs.

**Never go back to a release from before `V46` once any form was signed with the third version of its words.** From `V46` on, every form has them, also one that Staff gave somebody to sign. The older release can't read such a form, so it can't make the copy of it for an old practice. This must be 0:

```
sudo runuser -u postgres -- psql filesacross -c "SELECT count(*) FROM transfers.signed_form WHERE words >= 3"
```

**Don't go back to a release from before Story 3.8 while something of it still waits.** The older one doesn't know the email that tells an old practice about the end of a request, and it writes nothing into the log of changes. The same holds for a release from before Story 5.5 **while the entry of a deleted note waits**: that one doesn't know this kind, so it refuses the entry, says so every 15 minutes, and keeps it until a newer release runs. Until then, a restored backup would bring the note back, and the log of changes wouldn't say so. A release from before Story 5.4 does the same **while the entry of a request that was opened again waits**. What is open again goes on there as usual, but it has no button to open one, and when such a request ends before it was sent, its old practice is told a second time. Both numbers must be 0:

```
sudo runuser -u postgres -- psql -d filesacross -c "SELECT (SELECT count(*) FROM core.email WHERE template = 'REQUEST_ENDED' AND state = 'WAITING') AS emails, (SELECT count(*) FROM core.outside_entry) AS entries"
```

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
| What was deleted?   | `sudo grep "unsigned requests" /var/log/filesacross/release.log`         |
| Which backups?      | `sudo filesacross-backup --list`                                         |

### Create or reset the Super Admin

Only this command on the server can do it. No page of the website can.

```sh
sudo filesacross-account
```

It asks for the email address and shows a link that works once, for 30 minutes unless you changed it. Open it in your own browser at once, scan the QR code with an authenticator app, and choose a password. Then save the ten recovery codes, which are shown only once. Keep them in a password manager or on paper, not only on the phone.

- **When only the phone is lost:** choose **I lost my phone: use a recovery code** on the sign-in page. It needs no command. The old app, all remembered computers and all other sessions stop at once. Then connect a new app and save the new codes.
- **When a computer is lost:** sign in on another one, choose **Account security**, then **Forget all my computers**. Every computer then needs a code again, and all other sessions end. If the recovery codes were on it, make new ones on the same page.
- **The last way, when the password is lost, or the phone and all recovery codes:** `sudo filesacross-account --reset`. The old password, the old authenticator app, the recovery codes, all remembered computers, all sessions and a lock end immediately, and it shows a new link. The email address stays.
- **The link is a secret until it is used.** The log `/filesacross/administration` keeps everything that the terminal shows, so it keeps the link and the email address too. Whoever can read that log could use the link before you. Use it at once. If it says that it can't be used although you never opened it, run the command with `--reset` immediately.
- After 5 wrong tries in a row, signing in stays closed for 15 minutes, also with the right details. Both are the standard values, unless you changed them.

**Passkeys take the place of all this.** On **Account security**, add two passkeys on two separate devices, and use each one once. With the second first use, the password, the authenticator app, the recovery codes and the remembered computers are removed, and only the passkeys let you in. Until then the old way works as before.

- **When one device is lost:** sign in with the other one, add a new passkey, use it, then remove the lost one. Every session that it opened ends at once. Until then the lost one still works for whoever can unlock it. So if somebody else may have it and know its PIN, don't wait for a new device: run `sudo filesacross-account --reset` at once.
- **When both devices are lost:** `sudo filesacross-account --reset`. It removes both passkeys, ends every session, and shows a link that sets up two new ones, in one browser and within its 30 minutes, unless you changed them. There is no other way back in. So the way into AWS must never depend on the same two devices.
- **After restoring any backup** from before the last change of the passkeys, or before the last `--reset`, run the command with `--reset` at once. Otherwise what you removed works again: a lost or stolen passkey, or the old password.
- **Never go back to a version from before the passkeys** once both have been used. It knows only the password, which is gone, so it lets the Super Admin in no more. Go on to a newer version instead.
- **When the page says that there were too many tries,** this internet connection is blocked for 15 minutes, unless you changed that, for example because somebody else on it tried. Try another network, such as the one of your phone.
- A passkey works only at the exact address of the staff app. If that address ever changes, no passkey works any more, and the command is the only way.
- Signing in with a passkey doesn't need AWS KMS.

The secret of the authenticator app is encrypted with its own key in AWS KMS. The Java server has no way to AWS, so it asks a small program on the same server, which can only do that: `filesacross-kms.socket`. The link in an email that still waits is encrypted with the same key. If AWS KMS can't be reached, nobody can sign in, but whoever is signed in stays so. `journalctl -t kms-one` shows why.

### When an email comes back

An email to an old practice is another matter: the program stops the address for every practice, and the page of the request says so. Then somebody phones the old practice. If the address is right all the same, they record that call in the program, and each practice sends its request again. After "marked as spam", the Super Admin must confirm the call too. Nothing has to be done in AWS.

"Not delivered" is different: Amazon SES never tried, so the address isn't stopped, and the request can't be sent again to the same address. The practice withdraws it and prepares a new one, or phones the old practice. Look for the reason first, as for everybody else below, because the email of a new request could end the same way.

For everybody else, the list of people shows it beside the name:

- **"No such mailbox":** correct the address there and send it again.
- **"Came back":** the address may be right. The mailbox may be full, or its provider refused the email. When the mailbox accepts emails now, send it again.
- **"Marked as spam":** talk to the person before you send another one. Too many of these, and AWS stops all sending.
- **"Not delivered":** Amazon SES accepted the email and never tried to deliver it. That alone doesn't say whether the address is right. The log of the server has an ERROR line, "Amazon SES did not try to deliver the email", with the ID that Amazon gave the email, and the reason. The line names nobody. To see which email it was, and for a request also the address:

  ```sh
  sudo runuser -u postgres -- psql filesacross -c "SELECT e.template, e.practice_id, s.address FROM core.email e LEFT JOIN transfers.request_sending s ON s.grant_id = e.grant_id WHERE e.message_id = 'ID_FROM_THE_LINE'"
  ```

  `Reject` means that Amazon found something bad in our email. A reason that ends with `SuppressionList` is a list of Amazon. Our emails should pass over it: look at [step 9](#9-emails). If the address is in **Amazon SES**, **Suppression list**, and the mailbox accepts emails now, remove it there, and then send again. `Suppressed` alone is a list of Amazon for all its customers, which nobody else can read or change. An address leaves it after up to 14 days. `EmailValidationSuppressed` comes from a check of Amazon that we never switched on.

- **"Could not be sent":** Amazon SES refused this one email, or could not be reached for about 9 hours. `journalctl -t email-one` on the server shows the name of the problem.

A report can get lost: AWS doesn't promise every one. "Sent" therefore proves neither that an email arrived nor that it didn't.

### When a signed form was changed

Whenever the server opens a signed form, it checks that the stored file is exactly what was signed. If it isn't, nobody gets the file, and the Super Admin gets one email about it, which names the ID of the file. If that email can't be sent, there is another one the next time that somebody opens the file. The log of the server also has one line: "A stored file isn't what it was". If the file fits again later, it opens as before, at most a minute later.

This never happens by itself: somebody or something changed the store. **AWS doesn't show who changed or hid a file.** **CloudTrail**, **Event history**, shows only changes of the bucket itself and of the key, such as other rules or rights. Look there first, because such a change can be the reason. In S3 you see when each version was made.

1. Ask the database for the name of the file in the store, with the ID from the email. On the server:

   ```sh
   sudo runuser -u postgres -- psql filesacross -c "SELECT stored_name, size, made_at, changed_at FROM core.stored_file WHERE id = 'ID_FROM_THE_EMAIL'"
   ```

2. In **S3**, open the bucket of the stack `filesacross-evidence`, switch on **Show versions**, and search for that name.
3. If there is a **Delete marker**, delete only that marker, and nothing else. The version below it is there again.
4. If there is more than one version, the oldest is the one that was signed. Copy it to your computer, delete the newer versions, and open the form again in the app. The server says whether it is right.
5. If there is only one version, or none, the signed form can't be repaired. The patient can't sign the same one again, because it stays signed. Staff must make a new Request, and the patient signs that one.

A version that isn't the newest is gone after 28 days, unless it is locked. So don't wait.

If the store can't be reached, nobody can sign or open a signed form, and the page says so. `journalctl -t file-one` on the server shows the name of the problem.

### When the log of changes is late

The server writes each withdrawal, each closed request, each email address that was stopped, replaced or confirmed again, and each deleted note into the log of step 3 C, a few seconds after it happened. When that doesn't work, the change counts all the same. Its entry waits in the database, and the server tries again every minute, in the same order.

When the oldest entry has waited for more than 15 minutes, `/var/log/filesacross/server.log` has an ERROR line, and another one every 15 minutes:

```
The log outside the database is late: 3 entries wait, the oldest for more than 15 minutes
```

**Nobody is alerted yet.** Until Story 6.6 does that, somebody must look for this line. While entries wait, a lost database takes them with it, and nobody would know what a restore brought back. `journalctl -t log-one` on the server shows the name of the problem. The usual ones: the stack `filesacross-changes` is missing, or the server was set up from a commit before Story 3.8, so it has neither the program `log-one` nor the line `CHANGES_BUCKET=` in `/etc/filesacross/settings`. Then [rebuild the server](#rebuild-the-server). As soon as it works, everything that waited is written.

An entry that the log refuses for good doesn't keep the others back. It stays in the database, is tried again every 15 minutes, and has its own ERROR line each time:

```
The log outside the database refuses the entry 0190c1a0-0000-7000-8000-00000000abcd, and it stays in the database
```

The usual reason is a server that was set up from an older commit than its release, so that its `log-one` doesn't know this kind of entry. Then rebuild the server too. Until then, that change is missing in the log.

### Replace a database password

1. Change the value in Parameter Store.
2. On the server, run `sudo filesacross-release <version>` with the version that runs already. It gives PostgreSQL all three passwords, restarts the server and checks it. The sites are off for some seconds.

Every start of the server does the same with the new values, so a restart or a release in between does no harm.

### Replace the key of the links

Do this when somebody may have seen it. The keys have numbers, and the server always gets the newest one and the one before.

1. In Parameter Store, add `/filesacross/production/link-key-2`, or the next number, with a new value as in [step 2](#2-the-passwords-and-the-key-of-the-links). **Never change the value of a number that was used:** emails that still wait with it couldn't leave.
2. On the server, write that number into the line `LINK_KEY_VERSION=` of `/etc/filesacross/settings`, and run `sudo systemctl restart filesacross`. **The next time that you [rebuild the server](#rebuild-the-server), enter the same number as `LinkKeyVersion`.** Otherwise the new server uses the key that somebody may have seen. Don't change it in the stack before that: it would restart the server and change nothing else.
3. **Keep the oldest key until no link that was made with it is open any more**, because each reminder makes the link again. On the server, this says for how many the time isn't over, for each number:

   ```
   sudo runuser -u postgres -- psql filesacross -c "SELECT key_version, count(*) FROM core.access_grant WHERE purpose = 'UPLOAD' AND ended_at IS NULL AND core.end_with_stops(made_at, expires_at, now(), basis) > now() GROUP BY key_version ORDER BY key_version"
   ```

   When the oldest number isn't there any more, delete its parameter. An email that waits for a suspended practice belongs to such a link too. Don't replace the key again before that, unless somebody may have seen it: the server only knows the newest two. Then no reminder is sent for the oldest links, the log says `can't be reminded, because the key of its link is missing or wrong` once for each after a start, and the practice sees that it must phone. The server also starts without the key before the newest one, and then says `WARNING: there is no link-key-` with its number.

**When a key is missing or isn't the one that made a link,** the emails that need it wait, and all others leave. The server looks at them again every 15 minutes, and each time `/var/log/filesacross/server.log` says `waits, because the key of its link is missing or wrong` with the ID of the email. Once the right key is back and the server is restarted, they leave. An email that can't leave until its link has less than 7 days left never leaves. The practice then sees that it never reached the old practice, and phones.

Links that were sent already keep working: the database knows them by a hash, which doesn't need the key. So a new key alone doesn't end a link that somebody has seen.

The same keys protect the 6-digit codes in emails. A code from before a new key still works as long as the server has the key that made it. Without that key, the code counts as wrong, and whoever typed it can ask for another one.

The server also counts wrong codes by the network they come from, under a hash made with the newest key. **A new key therefore starts that count again**, and a network that is blocked can try again at once. The count for each link goes on, so a link is still locked after 20 wrong codes, unless you changed that number.

### Before requests are really sent

Requests to old practices are sent from Story 3.3 on. Before the first real one:

- **The server must have been set up from a commit that has Story 3.3.** A release doesn't bring the programs `email-one`, `file-one` and `secret`. With an older `email-one`, every email to an old practice fails for good, and with an older `file-one` no form is locked. `LINK_KEY_VERSION` must be in `/etc/filesacross/settings`, and `evidence.yaml` updated.
- **No older release may run from then on.** An older one doesn't know what was sent. It would show an address as confirmed from which emails came back.
- **Story 3.10 must be installed, with the programs of the server from the same commit.** Only it can confirm the same address again after an email came back. An older `email-one` doesn't understand that an email was marked as spam, and an older `log-one` refuses to write down that an address was confirmed again. `email.yaml` must be updated too, and [step 9](#9-emails) says what to look at afterwards.
- **The server needs the program `log-one` from Story 3.9 on.** A release doesn't bring it. An older one refuses to write down that the address of an old practice was replaced, and the log of the server then says "refuses the entry".
- SPF, DKIM and DMARC must pass, as in [step 9](#9-emails), and the page behind the link must exist (Story 3.4).
- **The page for typing the reference must be able to answer.** The email names the website, where an old practice can type the reference. That page only sends people on to `secure.filesacross.com`, which must open the request then (Story 3.6).
- **The server needs the package `fontconfig`** from Story 3.5 on. Without it, an old practice sees the request and the signed form, but can't download the form as a PDF. The server log then says "The fonts of the PDFs can't be used" at each start, and has another error at each try. A server that is set up now has it. On an older one, `rpm -q fontconfig` says whether it is there, and `sudo dnf install fontconfig` adds it. The fonts themselves are in the release (Noto, under the SIL Open Font License 1.1).

### Before practices send files

Until this is done, the page of a practice says "please phone" as before, and no file can be sent. **Don't do it before the scanner is built and tried**, because what a practice sends is only kept for some days and then deleted. Since Story 4.6, a file that passed is copied to a second store and released to the practice. Since Story 4.7, the practice can download it.

Upload `records.yaml`, name the stack `filesacross-records`, and enter the same `StaffHost` and `VisitorHost` as for the server.

- **Creates:** a private store for incoming files, another one for received files and a third one for blocked files, a key that only these three use, and the rights of the server there. Also the virus scanner of AWS for this store (GuardDuty Malware Protection for S3), and a queue for its results. The server can take in a file, read it to check it, copy it to the store of received files, move it on to the store of blocked files, and delete it in all three. It can read a received file, which it needs to give a practice an address for a download. No program on the server reads one itself. The key costs money each month from here on, and so do the files while they are there. The scanner costs money for each file and each GB that it scans.
- **How long files stay:** the server deletes each at its own time. If it ever forgets one, the store removes it after 14 days, and an upload that nobody finished after 4 days. There are no older versions, so what is deleted is gone. No rule of the store of received files deletes anything by its age, because that could be a file that must stay. Only the server deletes there. A blocked file stays 7 days (a setting, 30 at most), and the store of blocked files removes it after 35 days if the server forgets it.
- **Can't be undone:** nothing yet. Later, deleting the key makes every file unreadable.
- **To undo:** set `Uploads` to `none` in the stack `filesacross-server` first, because it uses this one. The store and the key stay on purpose, and are charged until you delete them by hand.

Then the server needs to know the store. With `Uploads` at `closed`, the server can only delete files, and nobody can send one. With `open`, practices can.

- **A new server:** choose the value of `Uploads` in `server.yaml`, also each time that you [rebuild it](#rebuild-the-server).
- **The server that already runs** reads that only when it is new. Changing `Uploads` in the stack gives it the rights, and restarts it. Afterwards, write these five lines into `/etc/filesacross/settings`, in place of those that are there, and run `sudo systemctl restart filesacross caddy`:

  ```
  UPLOADS=aws-s3
  INCOMING_ADDRESS=the IncomingAddress from the Outputs of the stack filesacross-records
  RECORDS_ADDRESS=the RecordsAddress from the same place
  LOCKED_ADDRESS=the LockedAddress from the same place
  SCAN_RESULTS=the ScanResults from the same place
  ```

- **If the address is wrong:** with `UPLOADS=aws-s3`, the server doesn't start unless `INCOMING_ADDRESS`, `RECORDS_ADDRESS` and `LOCKED_ADDRESS` begin with `https://` and `SCAN_RESULTS` is there. It then says so in `/var/log/filesacross/server.log`, and tries again every 2 seconds. With `UPLOADS=` empty it starts with any address, because it must also run without a store. Nobody can send a file then, but deleting also needs all three addresses: with a wrong one nothing is deleted, and the log has an error for each file that should be gone for more than a day. So with an `INCOMING_ADDRESS` and no `RECORDS_ADDRESS` or no `LOCKED_ADDRESS`, the server never starts.
- **To stop all uploads at once:** empty the line `UPLOADS=`, and run `sudo systemctl restart filesacross`. What was sent before is still checked, released to the practice or deleted in time: **this doesn't stop a release**. Never set `Uploads` to `none` while files are in the store, because the server could no longer delete them.

A server that was prepared before this was built also needs the new programs: run `setup.sh configure` of the new commit, or rebuild it.

**A server that already had the store of incoming files before Story 4.6** needs the store of received files before the new release, in this order. In another order, the new server doesn't start, or can't delete anything:

1. Update the stack `filesacross-records` with the new `records.yaml`. It makes the second store and its address.
2. Update the stack `filesacross-server` with the new `server.yaml`.
3. Add the line `RECORDS_ADDRESS=` with the `RecordsAddress` to `/etc/filesacross/settings`.
4. Run `setup.sh configure` of the new commit. It brings `record-one` and its socket.
5. Install the release.

**A server that already had the store of received files before Story 4.7** needs two things before the new release, or each download says that the files can't be reached:

1. Update the stack `filesacross-records` with the new `records.yaml`. It lets the server read received files, which an address for a download needs.
2. Run `setup.sh configure` of the new commit. It brings `download-one` and its socket.

**A server that already had these stores before Story 4.10** needs the store of blocked files before the new release, in this order. In another order, the new server doesn't start, or can't block or delete anything:

1. Update the stack `filesacross-records` with the new `records.yaml`. It makes the third store, its address, and the rights to put a file there and to delete one.
2. Update the stack `filesacross-server` with the new `server.yaml`.
3. Add the line `LOCKED_ADDRESS=` with the `LockedAddress` to `/etc/filesacross/settings`.
4. Run `setup.sh configure` of the new commit. It brings the new `record-one` and `log-one`, the larger limit of the socket, and the longer time to stop. The older release works with them, too.
5. Install the release.

**Going back to a release from before Story 4.10** isn't possible any more once somebody at a practice has blocked a file. The older release doesn't know blocked files: it never deletes them, nor moves one that still waits for that, and can't read the History of their requests. It can't send or read the emails about them either. This must give 0 before you go back: `SELECT count(*) FROM transfers.files_blocked`. It doesn't know the setting `WRONG_PATIENT_KEPT`, so what somebody chose there has no effect while it runs. This was read from the code of the older release, and not tried.

**When the release with Story 4.13 is installed**, a page that an old practice opened before it doesn't know that a link can go on for a missing file. When a record arrives without one of its files while such a page is open, it shows an empty form and doesn't say that the files arrived. Loading the page again helps. Once that visit is over, the new page is loaded.

**Going back to a release from before Story 4.13** isn't possible any more once the link of an old practice stayed open for a missing file. The older release takes that link for one that has ended, so nobody can add the file. It never releases what was added and sent, and never deletes it or the names of the files that were left out. This must give 0 before you go back: `SELECT count(*) FROM core.access_grant WHERE adding_from IS NOT NULL`. It doesn't know the setting `INCOMPLETE_LINK` either, so what somebody chose there has no effect while it runs. And when somebody has changed the words of the receipt for an incomplete record (`SENDING_RECEIPT_INCOMPLETE`) or of the emails about deleted files (`FILES_DELETED`, `FILES_GONE`) since then, put the standard words back first: the older release doesn't know `{UNTIL}` and `{ARRIVED_BEFORE}`. This was read from the code of the older release, and not tried.

**Going back to a release from before Story 5.9** isn't possible any more once the first email to a patient, or to whoever signed, was written. The older release doesn't know these emails, so it can't send one that waits, or read a report about one that left. Nor does it know the two entries of the log of changes about them. Both of these must give 0 before you go back: `SELECT count(*) FROM core.email WHERE template LIKE 'PERSON_%'` and `SELECT count(*) FROM core.history WHERE type IN ('PERSON_EMAILED', 'PERSON_NOT_EMAILED')`. It doesn't know the setting `PROBLEM_MESSAGES_PER_DAY`, so what somebody chose there has no effect while it runs. Each of these emails keeps a keyed hash of the address that it went to, in `core.email.address_hash`, so that a mark as spam stops exactly that address and nobody hears the same twice. Nobody can find out the address from it, and it is deleted with its request. The older release doesn't use it. Nobody is told anything while the older release runs, and nothing is told later. Calls to patients that are open stay, and the older release shows each of them, also one that isn't true any more. This was read from the code of the older release, and not tried.

**A server that already had these stores before Story 4.11** needs two things before the new release. Without them, no scan of a form on paper could be sent or opened:

1. Update the stack `filesacross-records` with the new `records.yaml`, and enter `StaffHost`. It lets the page of Staff send a scan to the store of incoming files.
2. Run `setup.sh configure` of the new commit. It brings `paper-one` and its socket.

**Going back to a release from before Story 4.11** is possible only until the first form on paper is confirmed. Afterwards, the older release doesn't know what signed those requests. These three must give 0: `SELECT count(*) FROM transfers.paper_form`, `SELECT count(*) FROM core.incoming_file WHERE purpose = 'PAPER_FORM'` and `SELECT count(*) FROM core.stored_file WHERE purpose = 'PAPER_FORM'`. The older release doesn't know that purpose, so it fails on a scan that still waits and on a copy that wasn't finished. Both are gone by themselves after a time: a scan at the latest 24 hours after it was sent, or whatever the setting says, and a little later its file.

**Going back to a release from before Story 4.9** is possible until somebody asks an old practice for more files for the first time. After that it isn't: the older release shows neither the practice nor the old practice what is missing, doesn't know the entry in the History, and would send the request again with the words of a first one. This must give 0 before you go back: `SELECT count(*) FROM transfers.files_asked`. And when somebody has changed the words of the email with the request (`REQUEST`) since then, put the standard words back first: the older release doesn't know `{SO_FAR}`. This was read from the code of the older release, and not tried.

**Going back to a release from before Story 4.8** isn't possible any more once a practice has confirmed the files of a request, or once an email said that they will be deleted. The older release doesn't know these emails, this receipt and these entries of the log of changes, so it can't send or write what waits. It also never deletes files that nobody confirms, and its email about new files doesn't name the day. It can't release files to a practice any more either: the database refuses a release that doesn't set the day when the files are deleted, and what is waiting stays at "Being checked". It doesn't know the three settings `UNCONFIRMED_RECORD`, `UNCONFIRMED_WARNING` and `UNCONFIRMED_LAST_WARNING`, so what somebody chose there has no effect while it runs. And when somebody put `{DATE}` into the words of the email about new files (`RECORD_ARRIVED`), the older release can't fill it in: put the standard words back first. All of these must give 0 before you go back: `SELECT count(*) FROM transfers.receipt WHERE kind = 'DELIVERY'`, `SELECT count(*) FROM transfers.delivery WHERE first_warned_for IS NOT NULL OR last_warned_for IS NOT NULL` and `SELECT count(*) FROM core.outside_entry WHERE kind IN ('FILES_CONFIRMED', 'FILES_NOT_COLLECTED')`. This was read from the code of the older release, and not tried.

**Going back to a release from before Story 4.7** is possible, and deletes nothing that was received. But nobody can download it until a newer release runs, and nothing else can be released to a practice: the older release gives a file no number, and the database refuses that. What is waiting stays at "Being checked", and is deleted in the end like any file that waits too long. Before you go back, this must give 0, because the older release doesn't know this email and fails on it: `SELECT count(*) FROM core.email WHERE template = 'RECORD_ARRIVED' AND state = 'WAITING'`. Only the refusal of the database was tested. The rest was read from the code of the older release.

**Going back to a release from before Story 4.6** is only possible while nothing was ever released, and while no copy can be there. Both of these must give 0: `SELECT count(*) FROM transfers.delivery WHERE released_at IS NOT NULL` and `SELECT count(*) FROM transfers.delivery WHERE copying_since IS NOT NULL`. The older release would delete what a practice received, and would never delete the copies.

**What a received file can't be protected from.** There are no older versions of received files, and no lock as for signed forms. Whoever takes over the server could read them, overwrite them or delete them, and then they are gone. They could also read incoming files that were never released: `record-one` copies each file that it is asked for, and `download-one` gives an address for the copy. An address for a download works for 60 seconds, for everybody who has it. That can't be ended earlier, also not by suspending the practice. The rights in `records.yaml` refuse an older address and every other way to read there. That was not tried on AWS.

**What happens to each file.** The scanner of AWS looks for viruses. Only when it says that there is none, `fetch-one` writes the file into `/var/lib/filesacross-check`, and `check-one` looks into it: a program without network, keys or settings, for one file at a time. Afterwards systemd empties the folder, however the program ended. Before the next file comes, it also ends every check that is still there. While it is fetched, 2 GB of the disk stay free.

**After an old practice has sent its files**, the server looks every 30 seconds at what goes on. When some aren't accepted, the page of the link asks what to do, and an email asks too after 5 minutes. When a check takes longer than 4 hours, both practices get one email. Without an answer after 72 hours, or without all results after 7 days, the files are deleted and the request is open again, as before they were sent. The 72 hours stand still while the practice is suspended or the address is on hold, but no file is kept longer than 13 days. The 5 minutes, 4 hours, 72 hours and 7 days are settings. The 13 days aren't, because they must end before the 14 days of the store.

**When everything that was sent is accepted**, the server copies the files to the store of received files: `record-one` asks Amazon S3 to do it, and no file comes through the server. Only when all of them are there, all of them are released in one step, with one receipt by email. When the request was withdrawn meanwhile, or anything else changed, the copies are deleted again. One hour after a release, the server asks the second store whether each file is there with its whole size, and only then deletes it in the first store. When one isn't there, it copies it again, keeps the first one, and the Super Admin gets an email. When any of that fails, it tries again every hour. While the practice is suspended or an address is on hold, the release waits. A copy that fails is made again after a minute, and then after longer and longer, up to an hour. Three deliveries are worked on at a time, one file of each in turn, so a large one doesn't keep the others waiting.

**When somebody at the practice downloads a file**, the server first writes it into the History of the request. Only then it gives the browser an address, which works for 60 seconds and tells the browser to save the file and not to show it. `download-one` signs that address, after it asked Amazon S3 whether the file is there with its whole size. The file goes straight from Amazon S3 to the browser. In the address, the file has the reference of the request and a number, and never its own name. When downloads don't work, look at `journalctl -t download-one`, and for `No address for the file` in `/var/log/filesacross/server.log`, which has the ID of the file. When that log says `The file <ID> was received, and it isn't in its store`, look at "A received file isn't in the second store any more" below.

**When somebody at the practice confirms that all files are the right patient's**, nobody can download them any more from that moment, and the server deletes every copy in both stores. It looks every 30 seconds for what must be deleted, deletes each file twice with an hour in between, and tries again every hour when that fails, for as long as it takes. This also goes on while the practice is suspended. After 24 hours, the Super Admin gets an email: see "They should have been deleted" below. An address for a download that was given out before works until its 60 seconds are over or the file is gone. Both practices get a receipt by email. The signed form, the receipts and the history stay.

**When somebody at the practice says that a file is someone else's, or can't tell**, it is blocked in the same moment: nobody can download it any more, and no page shows its name, apart from the page of the link for the mailbox that sent it. The server then moves it to the store of blocked files. That begins at once, and `record-one` asks Amazon S3 to do it. Afterwards, an address that was given out before doesn't work any more, also within its 60 seconds. When the move fails, the server tries again every minute, and after 10 minutes every 10 minutes. Nothing on the server can read a file in that store, look at a list of it, or move it back: **there is no way to unblock a file**, and the old practice must send it again. 7 days later (a setting, 1 to 30) the file is deleted in all three stores, twice with an hour in between, also while the practice is suspended. The request says how many files are blocked, and the History who said what about which number. The practice and the Super Admin get an email. The old practice gets the request again with a new link, which says what to send again. When something is in the way of that, the request waits until somebody at the practice asks for the files. An email to the Super Admin says it when a file isn't moved after 15 minutes: see "They were blocked" below.

**When nobody confirms the files**, the server deletes them 30 days after the practice got them, and the request is then "Not collected". Each practice can choose 7 to 60 days, and what it has received already keeps its day. The Reply Inbox of the practice is warned 7 days and 1 day before. While the practice is suspended, nobody is warned and nothing is deleted. Afterwards the day is later by that time, and there is a new warning first. Files are never deleted sooner than a day after the last warning was written, also when the server stood still, and not before that email has left. When it was given up, another one is written. This goes on for at most 7 days after the day of the files. Then they are deleted without it, or a mail service that doesn't work would keep them for ever. `/var/log/filesacross/server.log` then says `are deleted without a last warning having left`, and the History of the request says that the warning wasn't delivered. Look at why no email leaves when you see that line. A practice without a checked Reply Inbox gets no warning, and its files are deleted on their day all the same. Files that were all blocked because of a virus are deleted on their day without a warning, because nobody can do anything about them.

**When the clock of the server is wrong,** files can be deleted too early: the server decides by its own clock, and the database doesn't compare it with another one. This is accepted. When a day looks wrong, look at the clock with `timedatectl`.

**For the restore of a backup** (Story 6.9), files that were deleted after the restored moment: the restored database still shows them, but the stores don't have them any more. For each entry `FILES_CONFIRMED` or `FILES_NOT_COLLECTED` in the log of changes, the files of that delivery must go to "being deleted" again (`REMOVING`), and a request at Received without any file left becomes Complete or Not collected. No email is sent again. Deleting a file that is gone already is no error.

**For the restore of a backup** (Story 6.9), Upload Links that were for a missing file: for each entry `FILES_CONFIRMED` or `FILES_NOT_COLLECTED` in the log of changes, also end the Upload Link of that request (`core.access_grant`) and its visits (`core.link_visit`), and delete the names of the files that were left out (`core.refused_file` of all its deliveries). "Ask for more files" has no entry there. So after every restore, end each link that hasn't ended and has `adding_from`, with its visits and those names, before anybody can reach the server: the practice can ask for the files again. This was not tried.

**For the restore of a backup** (Story 6.9), files that were blocked after the restored moment: the restored database still offers them for a download. For each entry `FILE_BLOCKED` in the log of changes, the file whose ID is the mark of the entry (`core.incoming_file`) must go to "being deleted" (`REMOVING`) before anybody can reach the server. That deletes it in all three stores. Never make it downloadable again. End the Upload Link of that request and its visits too, as above. Then the practice asks for the right files again itself. This was not tried.

**For the restore of a backup** (Story 6.9): a backup from before a release leaves files in the store of received files that the database doesn't know, and a request at "Being checked" whose files are gone from the first store. Until that story, compare the store with the database by hand after a restore.

**When files wait too long, or something is wrong with one**, the Super Admin gets an email, at most one a day for the same problem. What happened to a single file is told once: when there was an email about the same problem less than a day ago, the next one says it. It says which of these it is:

- **The virus scanner gives no result.** The server asks for a new scan by itself, 30 minutes apart and at most 5 times for each file (settings). After that, the file only waits. 7 days after it was sent (a setting), it is deleted with the others, and the old practice is asked to send its files again. Look at `journalctl -t scan-one`, and in the AWS console at **GuardDuty**, **Malware Protection for S3**. A result about one of our files in a form that the server doesn't know is in that log as "unusable", with the kind of the problem. Some hours later it lies in the queue `filesacross-scan-results-unused`.
- **Our own check doesn't get to them.** This email also comes at once when three different files after each other got no answer. Look at `/var/log/filesacross/server.log`, at `journalctl -t fetch-one`, at `systemctl status 'filesacross-check@*'`, and at the free room with `df -h /var/lib`. When the check can't begin at all, for example because a part of the release is missing, no file loses a try, and the server tries again every 5 minutes. A file that ends the check 3 times is refused by itself.
- **They should have been deleted.** Look at `journalctl -t upload-one` and `journalctl -t record-one`.
- **They should have been deleted more than a day ago, because nobody confirmed them in time.** The practice still has them and can download them. Look in `/var/log/filesacross/server.log` for `The warning about the files of the delivery <ID>, or their end, failed`, with the kind of the problem. The server tries again every hour. Files of a suspended practice aren't counted, nor those that wait until the last warning has left. The server learns only how many there are, over all practices. To count them, the database role of the lookups (`filesacross_lookup`) can also read when a last warning was written (`transfers.delivery.last_warned_at`) and what an email is about (`core.email.about_id`), and nothing else of them.
- **They passed every check, and aren't released after an hour.** Look at `journalctl -t record-one`. The server goes on trying. When that log has nothing, look for `couldn't begin` in `/var/log/filesacross/server.log`.
- **They were copied and can't be released, and the copies aren't deleted after an hour.** Look at `journalctl -t record-one`, too. Nobody can open them.
- **They were blocked, and aren't in the store of blocked files yet.** Nobody gets a new address for them. Look at `journalctl -t record-one`, and for `A blocked file couldn't be moved` in `/var/log/filesacross/server.log`. The server goes on trying.
- **A file was another one than the scanned one when it was copied.** It is refused by itself, and nothing of it was released. This must never happen, so find out how somebody could write into the first store. The log of the server has the ID of the file.
- **The scanner found a virus after the release.** The file is still at the practice. When it is the scan of a form on paper that somebody has confirmed, the signed form stays, and both practices can open it: tell both. Phone the practice, which must not open it. Nobody can download it from then on, and the page of the request says why. Whoever downloaded it before can still have a copy on their computer. The page says that, too, and the History of the request shows who it was. `/var/log/filesacross/server.log` has the line `The file <ID> has a virus, and the practice <ID> has it already`. This says which practice that is, and its phone number: `sudo runuser -u postgres -- psql filesacross -c "SELECT name, phone FROM core.practice WHERE id = 'ID_OF_THE_PRACTICE'"`.
- **A received file isn't in the second store any more.** The server copies it again by itself as long as the first store still has it, which is at most 14 days after it was sent. Look in `/var/log/filesacross/server.log` for `its copy isn't there`, and then find out what deleted it. The email comes again each day until the copy is there.

**When what an old practice sent stops moving**, nobody gets an email about it. Each server looks at everything that was sent every 30 seconds, and decides whether to ask, to go on or to delete. When that fails for one of them, `/var/log/filesacross/server.log` says `The delivery <ID> couldn't be looked at`, with the kind of the problem, at most once an hour for each. The others go on.

- **Once or twice**, for example while the database restarts: nothing to do. The next run tries again.
- **Every hour, the same ID:** its request stays at "Being checked", and nobody is asked or told. Look at the kind of the problem first: a missing right, a full disk or a timeout concerns more than this one. When only this one fails, it is a fault of ours: put a release without it on the server. The next run then does what is due, and nothing needs to be corrected by hand.
- **Don't wait longer than its time.** One day after its time is over, its files are deleted anyway, also when the rest still fails. The request then goes back to "Opened" as soon as it can be looked at.

### Public pages

A public page is where the patients of a practice start by themselves, at `/p/` on the address for visitors. It is built, and **closed on every server**: no practice can switch one on, and every address answers as if it didn't exist. Nobody can change that on a screen.

- **What closes it:** the line `export FILESACROSS_PUBLIC_PAGES=` in [`server/bin/run-java`](server/bin/run-java). With anything else there, the server doesn't start and says why in `/var/log/filesacross/server.log`. Don't try to open it there.
- **When it opens:** in a later release, after its whole form and the privacy notice for it are finished.
- **Addresses stay taken.** An address that a practice ever used is on posters and websites, so no other practice gets it, and none that differs only in its hyphens or in letters and digits that look alike. The database refuses to change or remove one. After you [restore the database](#restore-the-database) to an earlier time, it doesn't know the addresses that were chosen later: ask those practices before others can choose.

### Forms on paper

Staff can print the form of a request, let it be signed with a pen, and attach a scan of it. It is built, and **closed on every server**, until a lawyer has read the words on the paper.

- **What closes it:** the line `export FILESACROSS_PAPER_FORM_ENABLED=` in [`server/bin/run-java`](server/bin/run-java). With anything else there, the server doesn't start and says why in `/var/log/filesacross/server.log`. Don't try to open it there.
- **What it also needs:** [the stores of files](#before-practices-send-files). A scan goes the same way as the files of an old practice: to the store of incoming files, and then through the virus scanner and our own check.
- **Where a scan stays:** when somebody has confirmed it, `paper-one` puts it where the signed forms are, with the same lock. The first one is deleted. One that nobody confirms within 24 hours is deleted, too (a setting).
- **When a scan can't be opened or confirmed:** look at `journalctl -t paper-one`. It has only the name of the problem. Four scans go out at once, at most two of them for one practice and its links, and the next one waits for 5 seconds. A line of 1 Mbit/s is enough for every scan.
- **When the server says that a scan isn't what was confirmed:** nobody gets it, and the Super Admin gets an email. Find out how somebody could write into the store of signed forms.

### Security updates

Security updates are installed on Sunday at 3:30 in Sydney. The server restarts when something was updated, which takes a minute or two. Caddy isn't part of that: a new version of it comes as a pull request, and needs `infra/server/packages.sh` and a rebuild. pgBackRest isn't either, and nothing reports a new version of it: look at its release page now and then.

## The deletion of what was never signed

Every night at 1:00 in Sydney, before the backup, `filesacross-dispose` deletes for good each request that was closed before anybody signed it, 30 days after it was closed. The patient's details and the history of the request go with it, unless another request of the same patient still needs the details. One line stays, which says only that a request was deleted, and when.

- **It can't be undone**, except by [restoring a backup](#restore-the-database).
- **It never deletes what was signed or sent.** The database itself refuses that, whatever the command asks for. It looks at each request itself, and at its form: only when all of it was closed at least 6 days ago, by the database's own clock, and was never signed, can the request, its form, their history and their emails go. When the same ID belongs to anything else too, such as a signed request or a person, nothing about it goes. The 6 days are the same whatever is set for the 30 days, which can be 7 to 90.
- It has its own role in the database and its own password, `disposal-db-password`. The running server never has it.
- **When it isn't sure, it deletes nothing and says so.** Nobody is told by itself yet, so now and then, look for these words in the log `/filesacross/release`. The first three come with the ID of the request:
  - `was not deleted`: it is due, but the database says that it must stay. A person must look at it.
  - `still waits, more than 3 days after it was due`: an unfinished file of its form can't be removed. A person must look at it.
  - `could not be deleted`: something failed. The next night tries again, so look at it only when it comes back.
  - `nothing was deleted, because` and `Nothing could be deleted`: the whole run failed. The next night tries again.
- It also runs while a practice is suspended.
- It doesn't run during a release, a restore or the weekly update, and never while a restored database is still closed. The log then says so, and the next night catches up.
- `sudo systemctl start filesacross-dispose` runs it at once.
- No server exists yet, so the first one is set up with all of this from the start.
- After going back to a release from before this deletion, the run of each night fails and deletes nothing.
- **The backups still hold it for a while:** see below. After a restore, the next night deletes again what was closed before the restored moment and is due. What was closed later is open again there, so somebody must close it again. The [log of changes](#restore-the-database) says which requests that are.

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
4. **After a restore to an earlier moment, look for signed forms that the database doesn't know.** What was signed after that moment is still in the store, but the database has no row for it, and its Requests wait for a signature again. Get the names from the database:

   ```sh
   sudo runuser -u postgres -- psql filesacross -At -c "SELECT stored_name FROM core.stored_file WHERE state = 'STORED' ORDER BY stored_name"
   ```

   Compare them with the names in the bucket of the stack `filesacross-evidence`, in **S3**. **Keep every file that is only in the store, and don't delete or hide it.** Tell the Super Admin the names and when the files were made. The file itself says who signed what and when. A few can also be left over from signatures that failed. A name that is only in the database means that a file is missing: see "When a signed form was changed".

5. **After a restore to an earlier moment, look for changes that it undid.** Requests that were withdrawn or closed after that moment are open again, their links work again as soon as the server opens, an email address that was stopped can be used again, one that was replaced counts again, and notes that were deleted can be read again. The log of changes says which ones. The server doesn't read it by itself yet (Story 6.9), so somebody must do it by hand before step 6:

   - In **S3**, open the bucket of the stack `filesacross-changes`. It has one folder for each line of numbers, and `--open` begins a new one after each restore. Take the files whose moment inside is later than the restored moment, in the order of their names. If a number is missing in the middle, an entry is missing.
   - **The last ones can be missing without any gap.** What still waited when the database was lost was never written, and no number shows that. So look in the logs of the server for the lines "is late" and "refuses the entry" from before the loss: see [When the log of changes is late](#when-the-log-of-changes-is-late). If there is one, ask the practices what they ended after that time.
   - Each file is one line: a version, the line of numbers, the number, the ID of the entry, the kind, the ID of the practice, the ID of what it is about, the mark, and the moment. The mark is only for an address, and for `FILE_BLOCKED` it is the ID of the file. It is "-" for the others. It says which confirmation of the address ended. The kinds are `REQUEST_WITHDRAWN`, `REQUEST_CLOSED`, `REQUEST_EXPIRED` and `REQUEST_REOPENED` for a request, `PERSON_NOT_BELIEVED` for what one signature was for, `ADDRESS_STOPPED`, `ADDRESS_REPLACED`, `ADDRESS_REVERSED` and `ADDRESS_CONFIRMED_AGAIN` for an old practice in the list, `NOTE_DELETED` for a note on a request, and `FILES_CONFIRMED` and `FILES_NOT_COLLECTED` for the files that came at one time (the ID is the one in `transfers.delivery`). `REQUEST_EXPIRED` means that the time of its link was over, so close it with that reason. `REQUEST_REOPENED` means that the practice opened it again, to the step before it was sent. `ADDRESS_REVERSED` means that a replacement was wrong and the earlier address counts again. `ADDRESS_CONFIRMED_AGAIN` means that an address was stopped, and then a call confirmed the same one again. Its mark is the one that was stopped.
   - **Treat every address that you stop because of this log as marked as spam:** `COMPLAINT`, and not `RETURNED`. No entry says which of the two it was. With `RETURNED`, one person of a practice could confirm an address again that needed the Super Admin. An address that came back first and was marked as spam later has two entries `ADDRESS_STOPPED` with the same mark.
   - **`ADDRESS_STOPPED` can also be about an address that the old practice doesn't have any more,** because the report came after it was replaced. Then the restored database has another mark for it. Look for the mark of the entry in `transfers.request_sending`. If it is there, its address belongs into `transfers.stopped_mailbox` as `COMPLAINT`, and every old practice in the list that has the same address is stopped too.
   - The log never says an address. So after `ADDRESS_REPLACED` or `ADDRESS_REVERSED`, stop the address that the restored database has, if its mark is the one in the entry, until somebody has phoned the old practice. After `ADDRESS_CONFIRMED_AGAIN` do the same, although the address was right: what had been sent before the call must stay dead, and only another call in the program gives the address a new mark.
   - An entry counts only for what the restored database already has from before the moment of the entry. An address that has another mark there was confirmed again, so the entry isn't about that. When you aren't sure, take the safe side: end the request, or stop the address. Both can be made new, and nothing that was sent can be called back.
   - **For a request, take its entries in the order of their numbers, and leave none out.** It can end, be opened again and end once more:
     - When the log says that it ended and was then opened again, first end it, with its link, and then put it back to the step before it was sent. **Never leave it as it is because it is open at the end anyway:** then the link that was sent before would work again. Do the same when the restored database has it as closed already.
     - Do that before the nightly deletion runs, because a closed request that nobody has signed would be deleted.
     - **When any of its entries says that it was withdrawn, it stays ended, whatever comes later.** The patient took the permission back, and the program never opens such a request again. So a later entry that says so is wrong or false.
     - When its last entry says that it was closed or over, it stays ended.
     - **When the last entries of the log can be missing, leave it closed.** One that says that it was withdrawn can be among them. The practice can open it again itself.
     - The program can refuse the step back, because it asks the same as when somebody presses the button: the signature is too old by now, the same form has an open request to the same old practice, or the form was signed without this one. Then the request stays closed, and nobody forces it. Tell the practice, so that it prepares a new one.
     - The log doesn't say that a request was sent again. So a later link is dead after the restore, and the practice must send the request again.
   - **`NOTE_DELETED` means: delete the note with this ID, if it is there.** If it isn't, it was written after the restored moment or its request is gone, and there is nothing to do. The entry doesn't say who deleted it. While its request is there, the database deletes a note only together with a row in `transfers.request_note_deletion` that names a Practice Admin of that practice, and refuses everything else, also from an administrator. So Story 6.9 needs a way of its own for this.
   - **`FILES_CONFIRMED` and `FILES_NOT_COLLECTED` mean: these files were deleted.** The practice confirmed them, or nobody did in time. The restored database still shows them, and each download fails. See "For the restore of a backup" in [Before practices send files](#before-practices-send-files).
   - **`FILE_BLOCKED` means: nobody may get this file again.** Somebody at the practice said that it is another person's, or couldn't tell. The restored database still offers it for a download. See "For the restore of a backup" in [Before practices send files](#before-practices-send-files).
   - **No patient hears of anything that you apply from this log.** They were told when it happened. By hand, in the database, that is so by itself: only the program writes these emails. So never end a request with the buttons of the program to apply an entry, and delete the emails that the restored database still wants to send to patients, because they are old news too: `DELETE FROM core.email WHERE template LIKE 'PERSON_%' AND state = 'WAITING'`. The command of Story 6.9 must tell nobody either, and make no call in `transfers.patient_call`. What the log doesn't have can be told twice: a request that nobody sent in time ends again by itself after the restore, and its patient is told again.
   - Whoever took over the server could have added false entries. So look at each one before you act on it.
   - **There is no command yet that applies them.** While there is none, don't open a restored system that real patients use.

6. Open it: `sudo filesacross-restore --open`. This deletes the database from before and makes a new full copy. On a new server, install the release next, with its version and SHA-256 from the summary of its workflow run. **It must be the version that ran last, or a newer one.** The list of installed versions was on the lost disk, so the server can't refuse one that is too old for the database.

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

If the [key of the links was replaced](#replace-the-key-of-the-links), enter its newest number as `LinkKeyVersion` in step 3. Otherwise the new server uses the old key again, which somebody may have seen.

This gives a new, clean server with the same database, address and packages. The sites are off for about 15 minutes. It is also how changes in `infra/server/` reach the server.

1. On the server, note the version with `readlink /opt/filesacross/current`. Then stop everything that uses the database disk, and disconnect it. AWS would otherwise pull it away from a running database:

   ```sh
   sudo systemctl stop 'filesacross-*.timer' filesacross caddy postgresql && sudo umount /data
   ```

2. Update the stack `filesacross-server` with `CreateServer` set to `no`. This deletes the server.
3. Update it again with `CreateServer` set to `yes`, the newest `ImageId`, and the `SetupCommit` you want, and the newest number of the key of the links as `LinkKeyVersion`.
4. When the update is complete, run `sudo filesacross-release <version>` on it, with the version that ran before.

Change `ImageId`, `SetupCommit`, `StaffHost`, `VisitorHost`, `SendingAddress` or `LinkKeyVersion` only in this way. [`Uploads`](#before-practices-send-files) has its own. With a new image, AWS would otherwise build the second server while the first still holds the disk, and fail. The others would restart the server and change nothing else, because it reads them only when it is new. No other stack has to change with `SendingAddress`.

## Make the database disk larger

It can never shrink again. Update the stack with a larger `DataDiskSize`, wait until AWS shows the new size, then run `sudo xfs_growfs /data` on the server. A rebuild does that by itself.

## What was tested, and what was not

Tested on a developer's computer, by `./check.sh`:

- The CloudFormation files with cfn-lint, and their promises in `tests/templates.test.mjs`: only ports 80 and 443, IMDSv2, encrypted disks, a kept database disk, narrow access.
- `Caddyfile` in the real Caddy: both sites, the security headers, invented visitor addresses, unknown hosts, limits for size and slow visitors, compression, and logs without tokens or whole addresses.
- `setup.sh`, the services and the release command on a throwaway Amazon Linux with the real PostgreSQL, Caddy and server: good, crashing, silent, half-working and interrupted releases, a wrong package, bad input, older versions, replaced passwords, a restart and a power failure. AWS is replaced by small stand-ins there, the certificates are invented, and the processor is the computer's own, not always ARM.
- The command for the Super Admin with the real package: set-up, sign-in, a remembered computer, a recovery code with a new app, and reset, and that the link, email address, passwords, codes and tokens are in no log of the server. The key in AWS KMS is replaced by a small stand-in there. One sign-in also goes through the real AWS command, with a stand-in for the service behind it.
- Emails with the real package and the real AWS command of Amazon Linux: an invitation goes from the server through `filesacross-email.socket` to stand-ins for Amazon SES and SQS on the same computer, its link works, and a returned email is shown beside the name. Also refused questions, every kind of character, warnings of the command, a service that refuses or doesn't answer, and that addresses and links are in no argument, on no disk and in no log. Also the email of a practice with its HTML part, its sender and its address for replies.
- The key of the links: that the server gets it with its number, the one before after a replacement, and doesn't start without the newest one. Without the one before it starts with a warning, but not when that one can't be read for another reason.
- The log of changes with the real AWS command of Amazon Linux: entries of requests, addresses and notes added through `filesacross-log.socket`, with the same stand-in for S3. Also the same entry twice, refused questions, and a store that refuses.
- Files with the real AWS command of Amazon Linux: added, read, locked and removed through `filesacross-files.socket`, with a stand-in for S3 on the same computer. Also refused questions, a file that is there already, one that didn't arrive whole, and a store that refuses.
- Uploads through `filesacross-uploads.socket`: started, signed, listed, put together and deleted, with a small stand-in for S3 and for the address that gives out the server's keys. The program itself also against MinIO, which refuses a part with another length or content than was signed. That no address, signature or ID of an upload is in the log.
- The release of files through `filesacross-records.socket`: copied, compared, blocked, deleted, exchanged, gone, slow and broken while the store says that all is well, with the same stand-in. The program itself also against MinIO. How long a copy takes was only measured with these.
- The addresses for downloads through `filesacross-downloads.socket`, with the same stand-in, and the program itself also against MinIO: that nobody can begin a download after 60 seconds, that the answer says to save the file, and that the address can't be changed to another file, name or kind. Nothing of this was tried on AWS: see below.
- Scans of paper forms through `filesacross-papers.socket`, with the same stand-in: 30 MB summed up, given and kept, a wrong sum, one that is there already, one that was changed later, and a store that refuses. The program itself also against MinIO.
- Results of the virus scanner through `filesacross-scans.socket`, with the real AWS command and stand-ins for SQS and GuardDuty, and the check of files through `filesacross-fetch.socket` and `filesacross-check.socket`: that it has no network and no settings, and sees no socket of another program. That nothing is left on the disk after an answer, after a kill while a file is fetched and while a ZIP is unpacked, after its memory ran out, on a full disk, and after the server died. That a file waits when there is no room, that a check which outlives its answer is ended before the next file, and that the server answers while a ZIP that wants to fill the disk is unpacked.
- That the server, Caddy and the database can't reach the address which gives out the server's AWS access.
- Backups with the real pgBackRest and PostgreSQL: restoring on a new server and to one moment, a wrong passphrase, deleted backups, a store that can't be reached, switching off and on, and the search of the Directory after a restore. MinIO takes the place of S3 there, and applies the server's rights from `backup.yaml`.
- The weekly update with stand-ins for the package manager and the restart.
- The public website in Chromium, Firefox and WebKit, with the headers that `website.yaml` sends, and the commands that build it for publishing. The rule and the records of the old domain only by reading `old-domain.json`.
- The waiting step of the release workflow, and the check of the approval, with invented answers.

**Not tested, because it needs AWS or the live addresses:**

- **The public website:** its stack, its certificate, its real headers and the page for an unknown address. **The old domain:** everything, also whether Cloudflare accepts each record.
- **The store of incoming files:** everything in the real S3: whether it accepts the rights, the key and the sums of the parts, whether a browser may send a part from our page, whether deleting is certain while a part still arrives, and the rules that remove what was forgotten. **The store of received files:** also everything: whether S3 copies with these rights and this key, whether it compares the tag of a file that came in parts, and how long it takes for a large file. The server waits 5 minutes for each. **The store of blocked files:** everything, also whether S3 moves a file there when nobody has the right to look at what is in it.
- **Downloads of received files:** everything in the real S3: whether AWS accepts the addresses of `download-one` with this key in KMS, whether it refuses them after 60 seconds, whether the two rules of `records.yaml` about the kind and the age of an address let these through and stop every other way to read, and whether it sends the three fixed headers.
- **Scans of paper forms:** everything in the real S3: whether a browser may send one from the page of Staff, and whether the store of signed forms takes one with this size, sum and key. Also a real printer, scanner and phone, and Safari.
- **The virus scanner:** everything in the real GuardDuty: whether the plan accepts its role, whether that role can also be limited to our account with `aws:SourceAccount` (AWS doesn't document it for this role, so it isn't there), how the tag of a file looks in a result, whether a new scan gives the same kind of result, and how long scans take.
- Creating the nine stacks, the report of the set-up to CloudFormation, and whether AWS accepts the access rights as written.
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
- **Emails:** that SES sends at all and accepts the email as the server writes it, that AWS accepts the rights as written, also with the name of a practice as the sender, the DNS records, and whether emails land in the inbox. Also that the events really reach the queue in the form that the server reads, with the reason why an email came back and with complaints, and that an automatic "out of the office" is left out. Of what is marked as spam: whether the report has the form that the server reads when Amazon gives no type, and whether it also comes when the kind of the complaint is there but empty. Of Amazon's own list: whether CloudFormation really switches it off, and whether an address that Amazon has on its list for all customers is still held back for up to 14 days. AWS doesn't say where all message data is stored: see step 9.
- **Signed forms:** everything in the real S3 and with its real key: that AWS accepts the rights and the rules as written, that the store refuses to replace a file, how long a signature takes with it, that hidden files are gone after their time, whether a hidden name can be used again, and everything about Object Lock: that the server may set and move on a lock with the limit of 36 days, that it can't shorten one, and whether a file can be locked again after its lock has ended.
- **The log of changes:** everything in the real S3: that AWS accepts the right and the rules as written, that the server can add and nothing else, that the same entry is refused in the form that `log-one` expects, that entries are gone after their time, and what it costs.
- Session Manager, the logs in CloudWatch, and the extra memory (zram).
- A real weekly update with its restart.
- Whether 2 GB is enough under load. The limits of everything that can run at once are more than that, and hardly anything ever needs its whole limit. The six programs for scans of paper forms have a limit of 240 MB together, and need about 20 MB each.

Certificates and their keys are stored on the server's encrypted system disk, because Caddy needs them there. Database passwords are not: they are read from Parameter Store at each start and stay in memory.

Backups were never tried on AWS. **Until a restore has worked there, no real information may be stored.**
