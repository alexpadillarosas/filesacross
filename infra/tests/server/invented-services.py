"""Takes the place of Amazon SES, SQS and S3 and of AWS KMS in the test, for the real AWS command.

It keeps what it gets in /run/invented, and the test puts there what it answers:
  email      the last request to SES, as JSON
  emails     a line for each request to SES, with the ID of the email. As in SES, no ID comes twice
  problem    "<HTTP status> <name>", then the message, with which SES refuses. {} becomes the address
  queue      a line "<text> <receipt>" for each report, separated by a tab
  files      a folder with each file of the store of signed forms
  changes    a folder with each entry of the log outside the database
  locks      a line "<name> <mode> <until>" for each lock that S3 gave a file
  scans      as "queue", for what the virus scanner said
  scans-again     a line for each new scan that was asked for
  incoming-slow   while it is there, a file comes only half, and the rest some seconds later
  incoming   a folder with each upload that is finished in the store of incoming files
  uploads    a folder with the parts of each upload that isn't: <name>/<number>
  uploads-stay     while it is there, ending an upload changes nothing, although S3 says yes
  uploads-hidden   while it is there, no list names an upload, although it takes and lists its parts
  files-problem   "<HTTP status> <name>" with which S3 refuses
"""

import base64
import hashlib
import json
import os
import re
import shutil
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from urllib.parse import parse_qs, urlsplit

HERE = Path("/run/invented")


def read(name):
    file = HERE / name
    return file.read_text() if file.exists() else ""


class Services(BaseHTTPRequestHandler):
    def do_POST(self):
        if self.path.startswith(("/invented-incoming/", "/invented-records/", "/invented-locked/")):
            return self.incoming()
        content = json.loads(self.rfile.read(int(self.headers["Content-Length"])))
        operation = self.headers.get("X-Amz-Target", self.path).split(".")[-1]
        known = {
            "/v2/email/outbound-emails": self.send_email,
            "ReceiveMessage": self.receive,
            "DeleteMessage": self.delete,
            "Encrypt": self.encrypt,
            "Decrypt": self.decrypt,
            "/object-malware-scan/send": self.scan_again,
        }
        known.get(operation, lambda _: self.problem(400, "UnknownOperation", ""))(content)

    # Amazon S3, as far as the server uses it.
    def file(self):
        """The file that is asked for, or None after a refusal."""
        if refusal := read("files-problem"):
            status, name = refusal.split()
            return self.xml_problem(int(status), name)
        (HERE / "files").mkdir(exist_ok=True)
        found = re.fullmatch(r"/invented-evidence/([0-9a-f-]{36})(\?x-id=\w+|\?retention)?", self.path)
        if found:
            return HERE / "files" / found[1]
        # There, the server may only add.
        entry = re.fullmatch(r"/invented-changes/([0-9a-f-]{36}/\d{12}-[0-9a-f-]{36})(\?x-id=\w+)?", self.path)
        if not entry or self.command != "PUT":
            return self.xml_problem(400, "InvalidRequest")
        (HERE / "changes" / entry[1]).parent.mkdir(parents=True, exist_ok=True)
        return HERE / "changes" / entry[1]

    def is_signed(self, asked):
        return asked.get("X-Amz-Security-Token") == "invented-role-token" and "X-Amz-Signature" in asked

    # The store of signed forms, as paper-one asks it: with a signature in the address.
    def evidence(self):
        address = urlsplit(self.path)
        asked = {one: found[0] for one, found in parse_qs(address.query, keep_blank_values=True).items()}
        if not self.is_signed(asked):
            self.rfile.read(int(self.headers.get("Content-Length") or 0))
            return self.xml_problem(403, "AccessDenied")
        self.path = address.path
        if self.command == "PUT":
            return self.do_PUT()
        if file := self.file():
            if not file.exists():
                return self.xml_problem(404, "NoSuchKey")
            self.send(200, file.read_bytes(), [("ETag", '"invented"')])

    def do_PUT(self):
        if self.path.startswith("/invented-evidence/") and "X-Amz-Signature" in self.path:
            return self.evidence()
        if self.path.startswith(("/invented-incoming/", "/invented-records/", "/invented-locked/")):
            return self.incoming()
        content = self.rfile.read(int(self.headers["Content-Length"]))
        if self.path.endswith("?retention"):
            return self.lock(content.decode())
        if file := self.file():
            sum_ = base64.b64encode(hashlib.sha256(content).digest()).decode()
            # As the rule of the store demands.
            if self.headers.get("If-None-Match") != "*":
                self.xml_problem(403, "AccessDenied")
            elif self.headers.get("x-amz-checksum-sha256") != sum_:
                self.xml_problem(400, "BadDigest")
            elif file.exists():
                self.xml_problem(412, "PreconditionFailed")
            else:
                file.write_bytes(content)
                self.send(200, b"", [("ETag", '"invented"')])

    def lock(self, content):
        if file := self.file():
            if not file.exists():
                return self.xml_problem(404, "NoSuchKey")
            mode, until = (re.search(f"<{part}>([^<]+)</{part}>", content)[1] for part in ("Mode", "RetainUntilDate"))
            with (HERE / "locks").open("a") as locks:
                locks.write(f"{file.name} {mode} {until}\n")
            self.send(200, b"")

    def do_GET(self):
        if self.path.startswith("/invented-evidence/") and "X-Amz-Signature" in self.path:
            return self.evidence()
        if self.path.startswith(("/invented-incoming/", "/invented-records/", "/invented-locked/")):
            return self.incoming()
        if file := self.file():
            last = int(re.fullmatch(r"bytes=0-(\d+)", self.headers["Range"])[1])
            if not file.exists():
                self.xml_problem(404, "NoSuchKey")
            elif not (content := file.read_bytes()):
                self.xml_problem(416, "InvalidRange")
            else:
                part = content[: last + 1]
                told = f"bytes 0-{len(part) - 1}/{len(content)}"
                self.send(206, part, [("ETag", '"invented"'), ("Content-Range", told)])

    def do_HEAD(self):
        self.incoming()

    def do_DELETE(self):
        if self.path.startswith(("/invented-incoming/", "/invented-records/", "/invented-locked/")):
            return self.incoming()
        if file := self.file():
            file.unlink(missing_ok=True)
            self.send(204, b"")

    # The store of incoming files. LocalUploadStoreTest uses a real one, so this one only shows that the
    # question got here with the keys of the server's role, and what came of it.
    def incoming(self):
        content = self.rfile.read(int(self.headers.get("Content-Length") or 0))
        if refusal := read("files-problem"):
            status, name = refusal.split()
            return self.xml_problem(int(status), name)
        address = urlsplit(self.path)
        asked = {one: found[0] for one, found in parse_qs(address.query, keep_blank_values=True).items()}
        if not self.is_signed(asked):
            return self.xml_problem(403, "AccessDenied")
        if address.path.startswith("/invented-records/"):
            return self.records(address.path.removeprefix("/invented-records/"), asked)
        if address.path.startswith("/invented-locked/"):
            return self.locked(address.path.removeprefix("/invented-locked/"))
        name = address.path.removeprefix("/invented-incoming/")
        parts, file = HERE / "uploads" / name, HERE / "incoming" / name
        what = f"{self.command} {'uploads' in asked} {'uploadId' in asked}"
        answer = b""
        if "uploadId" in asked and (asked["uploadId"] != f"invented-upload-{name}" or not parts.is_dir()):
            return self.xml_problem(404, "NoSuchUpload")
        if what == "POST True False":
            parts.mkdir(parents=True)
            answer = f"<R><UploadId>invented-upload-{name}</UploadId></R>".encode()
        elif what == "PUT False True":
            (parts / asked["partNumber"]).write_bytes(content)
        elif what == "GET False True":
            answer = "".join(
                f"<Part><PartNumber>{part.name}</PartNumber><Size>{part.stat().st_size}</Size><ETag>\"invented\"</ETag>"
                f"<ChecksumSHA256>{base64.b64encode(hashlib.sha256(part.read_bytes()).digest()).decode()}</ChecksumSHA256></Part>"
                for part in sorted(parts.iterdir(), key=lambda part: int(part.name)))
            answer = f"<R><IsTruncated>false</IsTruncated>{answer}</R>".encode()
        elif what == "POST False True":
            file.parent.mkdir(exist_ok=True)
            file.write_bytes(b"".join(
                (parts / number).read_bytes() for number in re.findall(r"<PartNumber>(\d+)<", content.decode())))
            shutil.rmtree(parts)
            # As S3 does it for a large file, so that the connection stays.
            answer = b"   \n  <?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<R/>"
        elif what == "GET True False":
            wanted = HERE / "uploads" / asked["prefix"]
            answer = (f"<R><Upload><Key>{wanted.name}</Key><UploadId>invented-upload-{wanted.name}</UploadId></Upload></R>"
                      if wanted.is_dir() and not (HERE / "uploads-hidden").exists() else "<R/>").encode()
        elif what == "GET False False" and "list-type" in asked:
            wanted = HERE / "incoming" / asked["prefix"]
            answer = (f"<R><Contents><Key>{wanted.name}</Key><Size>{wanted.stat().st_size}</Size><ETag>\"invented\"</ETag></Contents></R>"
                      if wanted.is_file() else "<R/>").encode()
        elif what == "GET False False" and name:
            if not file.is_file():
                return self.xml_problem(404, "NoSuchKey")
            if self.headers.get("If-Match") != '"invented"':
                return self.xml_problem(412, "PreconditionFailed")
            return self.give(file.read_bytes())
        elif what == "DELETE False True":
            if not (HERE / "uploads-stay").exists():
                shutil.rmtree(parts)
        elif what == "DELETE False False":
            file.unlink(missing_ok=True)
        else:
            return self.xml_problem(400, "InvalidRequest")
        self.send(200, answer)

    # The store of the Records: a copy from the other one, a list, a removal and a download.
    def records(self, name, asked):
        folder = HERE / "records"
        folder.mkdir(exist_ok=True)
        if self.command == "PUT" and "x-amz-copy-source" in self.headers:
            source = HERE / "incoming" / self.headers["x-amz-copy-source"].removeprefix("invented-incoming/")
            if not source.is_file():
                return self.xml_problem(404, "NoSuchKey")
            if self.headers.get("x-amz-copy-source-if-match") != '"invented"':
                return self.xml_problem(412, "PreconditionFailed")
            if (HERE / "copy-slow").exists():
                time.sleep(12)
            if (HERE / "copy-breaks").exists():
                # S3 had already said that all is well.
                return self.send(200, b"  <Error><Code>InternalError</Code></Error>")
            shutil.copy(source, folder / name)
            return self.send(200, b"   <CopyObjectResult><ETag>\"another\"</ETag></CopyObjectResult>")
        if self.command == "DELETE":
            (folder / name).unlink(missing_ok=True)
            return self.send(204, b"")
        if self.command == "GET" and "list-type" in asked:
            wanted = folder / asked["prefix"]
            return self.send(200, (
                f"<R><Contents><Key>{wanted.name}</Key><Size>{wanted.stat().st_size}</Size><ETag>\"another\"</ETag></Contents></R>"
                if wanted.is_file() else "<R/>").encode())
        if self.command in ("HEAD", "GET") and not (folder / name).is_file():
            return self.xml_problem(404, "NoSuchKey")
        if self.command == "HEAD":
            return self.send(200, (folder / name).read_bytes())
        # As the signature says it, which S3 would check.
        if self.command == "GET" and asked.get("X-Amz-Expires") == "60" and "response-content-disposition" in asked:
            return self.send(200, (folder / name).read_bytes(), [
                ("Content-Disposition", asked["response-content-disposition"]),
                ("Content-Type", asked["response-content-type"]),
                ("Cache-Control", asked["response-cache-control"])])
        self.xml_problem(403, "AccessDenied")

    # The store of blocked files: a copy from the store of the Records and a removal. As records.yaml demands, it says
    # nothing about what it has.
    def locked(self, name):
        folder = HERE / "locked"
        folder.mkdir(exist_ok=True)
        if self.command == "PUT" and "x-amz-copy-source" in self.headers:
            source = HERE / "records" / self.headers["x-amz-copy-source"].removeprefix("invented-records/")
            if not source.is_file():
                return self.xml_problem(404, "NoSuchKey")
            if self.headers.get("x-amz-copy-source-if-match") != '"another"':
                return self.xml_problem(412, "PreconditionFailed")
            if (HERE / "copy-breaks").exists():
                return self.send(200, b"  <Error><Code>InternalError</Code></Error>")
            shutil.copy(source, folder / name)
            return self.send(200, b"   <CopyObjectResult><ETag>\"locked\"</ETag></CopyObjectResult>")
        if self.command == "DELETE":
            (folder / name).unlink(missing_ok=True)
            return self.send(204, b"")
        self.xml_problem(403, "AccessDenied")

    def give(self, content):
        self.send_response(200)
        self.send_header("ETag", '"invented"')
        self.send_header("Content-Length", str(len(content)))
        self.end_headers()
        self.wfile.write(content[: len(content) // 2])
        self.wfile.flush()
        if (HERE / "incoming-slow").exists():
            time.sleep(6)
        self.wfile.write(content[len(content) // 2 :])

    def xml_problem(self, status, name):
        words = f"<Error><Code>{name}</Code><Message>About {self.path.split('/')[1]}</Message></Error>"
        self.send(status, words.encode(), [("Content-Type", "application/xml")])

    def send(self, status, body, headers=()):
        self.send_response(status)
        for name, value in headers:
            self.send_header(name, value)
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        if self.command != "HEAD":
            self.wfile.write(body)

    def answer(self, content, status=200, headers=()):
        body = json.dumps(content).encode()
        self.send_response(status)
        for name, value in headers:
            self.send_header(name, value)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def problem(self, status, name, message):
        self.answer({"__type": name, "message": message}, status, [("x-amzn-ErrorType", name)])

    def send_email(self, content):
        (HERE / "email").write_text(json.dumps(content))
        message = f"0108-invented-{len(read('emails').splitlines()):06}"
        with (HERE / "emails").open("a") as emails:
            emails.write(message + "\n")
        if refusal := read("problem"):
            first, words = refusal.split("\n", 1)
            status, name = first.split(" ")
            self.problem(int(status), name, words.replace("{}", content["Destination"]["ToAddresses"][0]))
        else:
            self.answer({"MessageId": message})

    @staticmethod
    def queue(content):
        return {"invented-queue": "queue", "invented-scans": "scans"}[content["QueueUrl"]]

    # Amazon GuardDuty.
    def scan_again(self, content):
        file = content["s3Object"]
        with (HERE / "scans-again").open("a") as again:
            again.write(f"{file['bucket']} {file['key']}\n")
        self.answer({})

    def receive(self, content):
        messages = []
        for line in read(self.queue(content)).splitlines()[: content["MaxNumberOfMessages"]]:
            text, receipt = line.split("\t")
            sum_ = hashlib.md5(text.encode(), usedforsecurity=False).hexdigest()
            messages.append({"MessageId": receipt, "ReceiptHandle": receipt, "MD5OfBody": sum_, "Body": text})
        # As in AWS, an empty queue gives no list at all.
        self.answer({"Messages": messages} if messages else {})

    def delete(self, content):
        queue = self.queue(content)
        left = [line for line in read(queue).splitlines() if line.split("\t")[1] != content["ReceiptHandle"]]
        (HERE / queue).write_text("".join(line + "\n" for line in left))
        self.answer({})

    # Not encrypted, but bound to the context, as in KMS, and in the same form as in the file "aws".
    @staticmethod
    def context(content):
        context = content["EncryptionContext"]
        assert content.get("KeyId") == "invented-key" and set(context) == {"purpose", "person"}
        assert context["purpose"] == "authenticator" and re.fullmatch("[0-9a-f-]{36}", context["person"])
        return f"invented purpose=authenticator,person={context['person']}\n".encode()

    def encrypt(self, content):
        plain = base64.b64decode(content["Plaintext"])
        self.answer({"CiphertextBlob": base64.b64encode(self.context(content) + plain).decode()})

    def decrypt(self, content):
        closed, context = base64.b64decode(content["CiphertextBlob"]), self.context(content)
        if closed.startswith(context):
            self.answer({"Plaintext": base64.b64encode(closed[len(context) :]).decode()})
        else:
            self.problem(400, "InvalidCiphertextException", "")

    def log_message(self, *_):
        """Nothing goes to the log, which the test searches for secrets."""


# Several users write there.
os.umask(0)
ThreadingHTTPServer(("127.0.0.1", 4566), Services).serve_forever()
