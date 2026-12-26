# The checker of AWS CloudFormation files, with every library fixed by its checksum.
FROM python:3.13.18-slim-trixie@sha256:8ecf205d1da0963036b80808e1d91b2a92c6eb305ecf9e663b5b4934e33d0f1f
COPY requirements.txt /requirements.txt
RUN pip install --no-cache-dir --no-deps --only-binary :all: --require-hashes -r /requirements.txt
USER nobody
ENTRYPOINT ["cfn-lint"]
