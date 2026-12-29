"""Takes the place of Amazon SES, SQS and S3 and of AWS KMS in the test, for the real AWS command.

It keeps what it gets in /run/invented, and the test puts there what it answers:
  email      the last request to SES, as JSON
  emails     a line for each request to SES, with the ID of the email. As in SES, no ID comes twice
  problem    "<HTTP status> <name>", then the message, with which SES refuses. {} becomes the address
  queue      a line "<text> <receipt>" for each report, separated by a tab
  files      a folder with each file of the store of signed forms
  changes    a folder with each entry of the log outside the database
  locks      a line "<name> <mode> <until>" for each lock that S3 gave a file
  files-problem   "<HTTP status> <name>" with which S3 refuses
"""

import base64
import hashlib
import json
import os
import re
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

HERE = Path("/run/invented")


def read(name):
    file = HERE / name
    return file.read_text() if file.exists() else ""


class Services(BaseHTTPRequestHandler):
    def do_POST(self):
        content = json.loads(self.rfile.read(int(self.headers["Content-Length"])))
        operation = self.headers.get("X-Amz-Target", self.path).split(".")[-1]
        known = {
            "/v2/email/outbound-emails": self.send_email,
            "ReceiveMessage": self.receive,
            "DeleteMessage": self.delete,
            "Encrypt": self.encrypt,
            "Decrypt": self.decrypt,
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

    def do_PUT(self):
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

    def do_DELETE(self):
        if file := self.file():
            file.unlink(missing_ok=True)
            self.send(204, b"")

    def xml_problem(self, status, name):
        words = f"<Error><Code>{name}</Code><Message>About {self.path.split('/')[1]}</Message></Error>"
        self.send(status, words.encode(), [("Content-Type", "application/xml")])

    def send(self, status, body, headers=()):
        self.send_response(status)
        for name, value in headers:
            self.send_header(name, value)
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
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

    def receive(self, content):
        assert content["QueueUrl"] == "invented-queue"
        messages = []
        for line in read("queue").splitlines()[: content["MaxNumberOfMessages"]]:
            text, receipt = line.split("\t")
            sum_ = hashlib.md5(text.encode(), usedforsecurity=False).hexdigest()
            messages.append({"MessageId": receipt, "ReceiptHandle": receipt, "MD5OfBody": sum_, "Body": text})
        # As in AWS, an empty queue gives no list at all.
        self.answer({"Messages": messages} if messages else {})

    def delete(self, content):
        left = [line for line in read("queue").splitlines() if line.split("\t")[1] != content["ReceiptHandle"]]
        (HERE / "queue").write_text("".join(line + "\n" for line in left))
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
