# Test an upload before the real pages exist

A small page that shows whether the computer of a clinic can send files straight to Amazon's storage in Sydney, and what the virus scanner of AWS says about each kind of file. It is temporary, apart from the real system, and holds nothing about patients. **It makes its own test files. Nobody can choose a file of their computer in it.**

**Nothing here has been put online or tried on AWS yet.** What was tried, only on a developer's computer, is [at the end](#what-was-tested-and-what-was-not).

## Read this first

Looked up on the pages of AWS on 26 December 2026. Look again before you start, because AWS changes its terms.

**Benefits, and how to keep them**

- **Scanner:** 1,000 files and 1 GB scanned free of charge each month, for each region, **probably only in the first 12 months of the AWS account**. The pages of AWS don't agree, all read on 26 December 2026:
  - The [questions and answers](https://aws.amazon.com/guardduty/faqs/): "Malware Protection for Amazon S3 includes a 12-month Free Tier with 1,000 free requests and 1GB free each month."
  - The [announcement](https://aws.amazon.com/blogs/aws/introducing-amazon-guardduty-malware-protection-for-amazon-s3/): "for the first 12 months of account creation for new AWS accounts, or until June 11, 2025, for existing AWS accounts."
  - The [prices](https://aws.amazon.com/guardduty/pricing/) name no length: "This Free Tier applies to all accounts in every Region where the feature is enabled. After the Free Tier period concludes, standard pricing applies." The [guide](https://docs.aws.amazon.com/guardduty/latest/ug/pricing-malware-protection-for-s3-guardduty.html) names none either.
  - **So count on 12 months from the day the account was made, and on paying after that.** AWS goes by the account, the region and the month. One visit sends 510 MB, so one visit in a month stays inside, and a second one passes it. Scans that are asked for by hand don't count as free, and this test asks for none.
- **CloudFront:** 1 TB and 10 million requests a month are free with pay-as-you-go ([page](https://aws.amazon.com/cloudfront/pricing/pay-as-you-go/)). Don't choose a flat-rate plan if a page offers one.
- **Queue:** 1 million requests a month are free ([page](https://aws.amazon.com/sqs/pricing/)).
- **Credits:** if you want to apply for AWS Activate, decide that **before** this test, because everything here is charged from the first moment. Credits normally pay no earlier bills.

**Costs**

- **Scanner, above the free amount or after its time:** in the examples of AWS for US East, US$0.09 a GB and US$0.215 for 1,000 files ([page](https://aws.amazon.com/guardduty/pricing/)). We could not read the price for Sydney.
- **Storage:** charged by size, time and request, for about 1 GB that S3 deletes after about two days: it counts one day, rounds up to midnight UTC, and can take longer ([rule](https://docs.aws.amazon.com/AmazonS3/latest/userguide/intro-lifecycle-rules.html#intro-lifecycle-rules-number-of-days)). Sending files to AWS is free ([page](https://aws.amazon.com/s3/pricing/)). We could not read the prices for Sydney, so look at the [calculator](https://calculator.aws/). The marks that the scanner writes on files, its own requests and its notices are charged separately, by use.
- We expect less than a dollar for two visits. That is an estimate, not a price of AWS. The spending alert warns, but stops nothing.

**Can't be undone**

- A file that was sent and scanned was charged.
- Once the page is online, its address can be opened by anybody who knows it. Without a link from step 4 it does nothing.
- Whoever has a link can do more than press the buttons, until it runs out:
  - store **any content of exactly these sizes** in place of the test files, until you finish the upload with step 5. So never open what arrived;
  - see which parts have arrived, and the **number of our AWS account**, which S3 names in that list and in the signed addresses. It is no password, but keep it to yourself.
  - They can't read a file back or delete one. Send the link only to the person at the clinic, and finish the upload soon after the visit.
- The terms of AWS for GuardDuty apply from the moment the stack exists.

**Everything else can be undone** by step 7.

**Never use a real file, also not one without a name.** Ask the clinic first, and whoever looks after its computers: 510 MB can slow down a small connection, and on a mobile one it can cost the clinic money.

## Steps

You need this repository, Node, Java, and the AWS command line, version 2.32 or newer. Do step 1 of [the general guide](../README.md#1-spending-alert), the spending alert, before anything else.

### 1. Create the stack

In the AWS console, region **Asia Pacific (Sydney)**, **CloudFormation**, **Create stack**, upload `infra/upload-test.yaml` and name it `filesacross-upload-test`. It has no parameters. Tick that it may create access rights.

- **Creates:** a private store for the test files, which deletes each after about two days, the scanner for it, a private store for the page, which deletes only the links by itself, and keeps the page until step 7, a queue with its answers, the page's address at CloudFront, and a role that can use only these. **From here on it can cost money.**
- **To undo:** step 7.

### 2. Sign in for the commands

First build the maker of the files for step 6. It loads other people's build programs, so do it **before** the sign-in, or in another window. Then they never see your access:

```sh
infra/upload-test/invented-files.sh
```

Never make a permanent access key for the test. Take `TesterRole` from the **Outputs** of the stack:

```sh
aws login --profile filesacross-owner --region ap-southeast-2
aws configure set role_arn 'TESTERROLE' --profile filesacross-test
aws configure set source_profile filesacross-owner --profile filesacross-test
aws configure set region ap-southeast-2 --profile filesacross-test
aws configure set duration_seconds 43200 --profile filesacross-test
eval "$(aws configure export-credentials --profile filesacross-test --format env)"
export UPLOADS='UPLOADSBUCKET' PAGES='PAGESBUCKET' PAGE='PAGEADDRESS'
```

If AWS refuses because of the duration, write `3600` in place of `43200`. **Links then work for one hour only**, so make each one shortly before the visit. A link never works longer than this sign-in. When a command says that the sign-in has ended, repeat the line with `eval`. AWS lets nobody use a role who signed in as the root user.

### 3. Put the page online, and try it yourself

```sh
node infra/upload-test/test.mjs publish
node infra/upload-test/test.mjs prepare
```

The second command shows a link, and until when it works. Open it on your own computer, press **Start the 10 MB file** only, and then run step 5 with this link. It must say that the small file arrived, and that parts of the large one are missing.

### 4. At the clinic

Do this once at a New Practice and once at an Old Practice, on a computer that they use for work, with their usual browser.

1. Shortly before, run `node infra/upload-test/test.mjs prepare` again and send the new link. Check that it works long enough for the visit.
2. Open the link. If the page itself doesn't open, write down what the browser shows: then CloudFront is blocked, and nothing is known about the storage.
3. Press **Start the 10 MB file** and wait.
4. Press **Start the 500 MB file**. At about half, close the browser. Open the link again **in the same browser** and press **Start the 500 MB file**. It must say that it continues. The text under **Result** from before is still there. A private window forgets it, so take a photo there before you close it.
5. Copy the text under **Result**, or take a photo of it. It names the browser, the times and what was refused, and nothing about the clinic. The browser keeps it until the link has run out, and deletes it when the page is opened after that.
6. Note the kind of clinic, its internet connection, and any filter or virus scanner that its computer person knows of. Keep that in the private repository, not in this one.

| What the page says                                                 | What it means                                                                                                                                                                                                          |
| ------------------------------------------------------------------ | ---------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| Everything arrived                                                 | S3 itself listed every part with its whole size. Uploads straight to the storage work there                                                                                                                            |
| Can't be reached, or no answer: the connection was cut or blocked  | **The most likely sign of a filter.** The browser hides the answer of a filter, also its number, because a filter doesn't allow our page to read it. A lost connection looks the same, so try the same link on a phone |
| Nothing moved for 5 minutes, or no answer in 30 seconds            | The connection stayed open and nothing went through: a filter that holds it, or a very bad line. A slow line that still moves is never called this                                                                     |
| S3 has only some of the parts, although each was answered with 200 | Something between answered in place of S3, and nothing arrived                                                                                                                                                         |
| A number and "an answer that is not from S3"                       | A filter that allows our page to read its answer. Rare                                                                                                                                                                 |
| `403` and a word such as `SignatureDoesNotMatch`, `AccessDenied`   | S3 refused: a filter changed the request, the sign-in ended, or the stack has a wrong right                                                                                                                            |
| Something about the ticket of the link                             | The page came through, but not its small second file: a filter, or the line                                                                                                                                            |

### 5. Finish the upload and wait for the scanner

Use the whole link, in quotes:

```sh
node infra/upload-test/test.mjs finish 'LINK'
```

It says when the first and the last part arrived, puts each file together, and shows what the scanner said. The time counts from the moment S3 is asked to put the parts together, and the answer is asked for every 5 seconds. For a file that was finished before, it shows the answer without a time. If your connection breaks, it goes on asking, up to an hour. After that, repeat the command. Nothing else starts a scan here, so a result proves that **putting the parts together** started it.

### 6. Ask the scanner about each kind of file

Once is enough, and from your own computer only. One of the files holds the harmless text that every virus scanner reports. It is never written to your disk, but a filter in your network may still report it. **Never do this in a clinic.**

```sh
node infra/upload-test/test.mjs scans
```

This sends 17 files, one of each kind, and their time counts as in step 5. Copy the list into the report. For the reason why a file was not scanned, open **Amazon SQS**, the queue `ResultsQueue`, **Send and receive messages**, **Poll for messages**, and read `statusReasons`.

### 7. Remove everything

1. In **S3**, empty both stores with **Empty**. AWS deletes only empty ones.
2. In **CloudFormation**, delete the stack `filesacross-upload-test`. The page takes some minutes.
3. If a store or a rule whose name starts with `DO-NOT-DELETE-AmazonGuardDuty` stays, look whether another scanner uses it before you delete it by hand.
4. Remove the sign-in from this window, and end it:

   ```sh
   unset AWS_ACCESS_KEY_ID AWS_SECRET_ACCESS_KEY AWS_SESSION_TOKEN AWS_CREDENTIAL_EXPIRATION
   unset UPLOADS PAGES PAGE
   aws logout --profile filesacross-owner
   ```

5. Delete the part `[profile filesacross-test]` from the file `~/.aws/config`. The command line has no command for it.

## Measure on this computer

These need no AWS account and are not part of `./check.sh`, because they make and read large files:

```sh
node infra/upload-test/measure-upload.mjs        # 500 MB in parts, cut off halfway
infra/upload-test/measure-reading.sh             # the largest PDFs and ZIPs, in little memory
```

`invented-files.sh` also prepares the maker of all invented files. For the trial with a text reader, this writes 24 scanned letters, half of them about another person. Handwritten ones must be written by hand, about invented people:

```sh
infra/upload-test/invented-files.sh
java -cp "transfers/target/test-classes:transfers/target/classes:$(cat transfers/target/invented-files.classpath)" \
  com.filesacross.transfers.files.InventedFiles letters FOLDER
```

## What was tested, and what was not

Tested on a developer's computer, by `./check.sh upload infra app-tests java`: the page and the commands in Chromium, Firefox and WebKit with small files, an upload that is cut off and continued, blocked, refused, hanging and falsely confirmed uploads, signed addresses that are too old or used for something else, and two addresses that AWS itself published or made. The check of Java also makes one file through the command. MinIO took the place of S3.

**Not tested, because it needs AWS or a clinic:** the stack and its rights, CloudFront, the permission of the real S3 for another page to send files, the scanner and all of its answers, the sign-in, and every filter of a real clinic. The page also can't show how a clinic's own program saves an export, or whether a filter reads real documents differently from random numbers. The files are encrypted with S3's own key here, not with a key of ours as planned.
