# A throwaway copy of the server, for infra/tests/check-release.sh: the same system, programs and
# services, prepared by the same setup.sh. Only the AWS command is a stand-in.
FROM amazonlinux:2023.12.20261217.0@sha256:420626b3a88df1e5f87b9edb925aabe5ba35d1637b7ada340221f84895b61586

COPY server/packages.sh /setup/packages.sh
# The real image of Amazon has systemd, curl and iproute already.
RUN dnf --quiet --assumeyes install systemd iproute && /setup/packages.sh system
# On their own, so that a failed download doesn't repeat the others.
RUN /setup/packages.sh caddy
RUN /setup/packages.sh pgbackrest && dnf clean all

# Parts that would touch the computer around the container.
RUN systemctl mask systemd-udevd.service systemd-udev-trigger.service systemd-sysctl.service \
  systemd-modules-load.service systemd-resolved.service systemd-networkd.service getty.target \
  console-getty.service

COPY server /setup
COPY tests/server/aws /usr/bin/aws
COPY tests/server/invented-aws.service /etc/systemd/system/invented-aws.service
COPY tests/server/invented-aws.caddyfile /etc/invented-aws
RUN systemctl enable invented-aws.service
STOPSIGNAL SIGRTMIN+3
CMD ["/usr/sbin/init"]
