"""Takes the place of Amazon SES, Amazon SQS and AWS KMS in the test, for the real AWS command.

It keeps what it gets in /run/invented, and the test puts there what it answers:
  email      the last request to SES, as JSON
  emails     a line for each request to SES, with the ID of the email. As in SES, no ID comes twice
  problem    "<HTTP status> <name>", then the message, with which SES refuses. {} becomes the address
  queue      a line "<text> <receipt>" for each report, separated by a tab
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
