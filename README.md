# FilesAcross

Source repository for [filesacross.com](https://filesacross.com).

## Start it on a Mac

Install these free tools once:

| Tool                                                              | Version                             |
| ----------------------------------------------------------------- | ----------------------------------- |
| [Amazon Corretto](https://aws.amazon.com/corretto/) (Java)        | 25                                  |
| [Node.js](https://nodejs.org/)                                    | 26.15.1 (26.13 or later also works) |
| [Docker Desktop](https://www.docker.com/products/docker-desktop/) | A current version                   |

It also needs Python 3.9 or newer, which comes with Apple's Command Line Tools (`xcode-select --install`). The checks also need `openssl` and `perl`, which macOS and GitHub's computers have already.

Maven needs no installation: `./mvnw` downloads the right version.

```sh
./start.sh
```

This starts a PostgreSQL database, a store for the files that practices send, the server and both apps, then shows their addresses:

- Staff: <http://app.localhost:15173>
- Visitors: <http://secure.localhost:15174>

Press Ctrl-C to stop. The settings and passwords in `dev/` are fake, and the server refuses them in production. Use only invented people.

### Sign in as the Super Admin

The one Super Admin is created by a command, never on a page. While `./start.sh` runs, in a second terminal:

```sh
scripts/account.sh           # asks for an email address: use an invented one
scripts/account.sh --reset   # when the password, or the app and all recovery codes are lost
```

It shows a link that works once, for 30 minutes. Open it, scan the QR code with an authenticator app on your phone, and choose a password. Then save the ten recovery codes, which are shown only once, and you are signed in. The next time, sign in at the staff address with the **next** code of the app, because each code works only once.

If you lose the phone, choose **I lost my phone: use a recovery code** on the sign-in page. Each recovery code works once, and then you connect a new app and get new codes. If you lose a computer, sign in on another one and choose **Account security**, then **Forget all my computers**. The command with `--reset` is the last way, when the password or all recovery codes are lost too.

On **Account security**, the Super Admin can add passkeys: two, on two separate devices, each used once. From then on only they work. The password, the app, the recovery codes and the remembered computers are gone, and `--reset` gives a link for two new passkeys. An older version of FilesAcross can't let the Super Admin in after that, because it knows only the password that is gone. They work at `http://app.localhost:15173` in Chrome and Firefox, but not in Safari, which knows that address only with HTTPS.

After 5 wrong tries in a row, signing in stays closed for 15 minutes, also with the right details. These are the standard times and numbers: the Super Admin can change them on the page **Settings**. On the live server the command is another one: see [infra/README.md](infra/README.md#create-or-reset-the-super-admin).

### Invite somebody

Create a practice, choose its people, and invite an invented person. No email leaves a developer's computer: each one becomes a file in `target/emails/`, with the link in it. Open that link in a private window, because you are still signed in as the Super Admin in the other one. How the live server sends is in [infra/README.md](infra/README.md#9-emails).

The forms that somebody signs lie in `target/files/`. The live server keeps them in Amazon S3.

The files that a practice sends go to a small store in Docker (MinIO), as they would go to Amazon S3. Use only invented files, in Chrome or Firefox. On the live server nobody can send files yet: see [infra/README.md](infra/README.md#before-practices-send-files).

## Check it

```sh
npx playwright install chromium firefox webkit   # once, and after a Playwright update
./check.sh                                       # every check, all failures at the end
./check.sh lint app-tests                        # only some
```

GitHub runs the same checks on every pull request, and also CodeQL, a security scan of the code.

| To correct                      | Run                                            |
| ------------------------------- | ---------------------------------------------- |
| Formatting                      | `npm run format` and `./mvnw spotless:apply`   |
| API types after a server change | `./mvnw -DskipTests package` and `npm run api` |

## Folders

| Folder        | Contents                                                                          |
| ------------- | --------------------------------------------------------------------------------- |
| `core/`       | Java: shared by every product, and not about one industry                         |
| `transfers/`  | Java: record transfers                                                            |
| `server/`     | Java: web endpoints, settings, database structure. The only part that is deployed |
| `staff-app/`  | React app for staff, `app.filesacross.com`                                        |
| `secure-app/` | Light React app for visitors, `secure.filesacross.com`                            |
| `ui-tokens/`  | Every colour, by role                                                             |
| `website/`    | Public website, `filesacross.com`: see below                                      |
| `config/`     | Build settings shared by both apps                                                |
| `infra/`      | Servers and releases: see [infra/README.md](infra/README.md)                      |
| `dev/`        | Settings for a developer's computer                                               |
| `e2e/`        | Browser tests                                                                     |
| `scripts/`    | The checks                                                                        |
| `docs/`       | Project knowledge                                                                 |

## The public website

`website/` holds plain HTML pages. `npx vite website` shows them while you work. Anything that is missing, such as the legal business name, is shown in square brackets.

- **Every text is in `website/claims.json`,** with the stories that make it true. An empty list means that it claims nothing about the product, and `founder` is a promise that only the founder can keep. A test fails when a page and the list differ, so whoever changes a text also looks at its stories.
- **`website/first/` is the simple first page.** It is a website of its own, for the time before the product is open.
- `./check.sh website` opens every page in three browsers. How to publish is in [infra/README.md](infra/README.md#10-the-public-website).

## BMAD

The project uses the [BMAD Method](https://github.com/bmad-code-org/BMAD-METHOD) and is set up for Grok Build, Claude Code and Cursor. Start your agent in this folder and run `/bmad-help`.

| Folder            | Contents                                                                                      |
| ----------------- | --------------------------------------------------------------------------------------------- |
| `_bmad/`          | BMAD configuration                                                                            |
| `_bmad-output/`   | Planning and implementation documents. Kept in a separate private repository and ignored here |
| `.agents/skills/` | BMAD skills for Grok Build and Cursor                                                         |
| `.claude/skills/` | BMAD skills for Claude Code                                                                   |
