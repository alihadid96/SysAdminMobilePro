#!/usr/bin/env bash
# Starts real servers used by the integration and on-device tests (CI only; throwaway credentials).
set -u
sudo apt-get update -qq
sudo DEBIAN_FRONTEND=noninteractive apt-get install -y -qq openssh-server mosh htop tmux vim nano less x11-xserver-utils > /dev/null
sudo useradd -m -s /bin/bash tester || true
echo 'tester:T3st-Pass!' | sudo chpasswd
printf 'PasswordAuthentication yes\nKbdInteractiveAuthentication yes\nAllowTcpForwarding yes\nUsePAM yes\n' | sudo tee /etc/ssh/sshd_config.d/00-ci.conf > /dev/null
sudo mkdir -p /run/sshd
sudo systemctl restart ssh || sudo service ssh restart
ssh-keygen -t ed25519 -N 'key-pass' -f $RUNNER_TEMP/id_test -q
sudo mkdir -p /home/tester/.ssh
sudo cp $RUNNER_TEMP/id_test.pub /home/tester/.ssh/authorized_keys
sudo chown -R tester:tester /home/tester/.ssh; sudo chmod 700 /home/tester/.ssh; sudo chmod 600 /home/tester/.ssh/authorized_keys
sudo DEBIAN_FRONTEND=noninteractive apt-get install -y -qq inetutils-telnetd tigervnc-standalone-server tigervnc-tools > /dev/null || true
sudo nohup setsid systemd-socket-activate -l 2323 --inetd -a /usr/sbin/telnetd -E /bin/bash > $RUNNER_TEMP/telnetd.log 2>&1 &
mkdir -p ~/.vnc && echo vncpass | vncpasswd -f > ~/.vnc/passwd && chmod 600 ~/.vnc/passwd
nohup setsid Xvnc :8 -rfbport 5908 -interface 127.0.0.1 -SecurityTypes VncAuth -PasswordFile ~/.vnc/passwd -geometry 1024x768 -depth 24 > $RUNNER_TEMP/xvnc.log 2>&1 &
sleep 3
DISPLAY=:8 xsetroot -solid '#336699' || true
sudo ss -ltn | grep -q ':2323 ' && echo "TEST_TELNET_PORT=2323" >> $GITHUB_ENV || { echo "::warning::telnetd not listening"; cat $RUNNER_TEMP/telnetd.log; }
sudo ss -ltn | grep -q ':5908 ' && echo "TEST_VNC_PORT=5908" >> $GITHUB_ENV || { echo "::warning::Xvnc not listening"; tail -20 $RUNNER_TEMP/xvnc.log; }
which mosh-server && echo "TEST_MOSH=1" >> $GITHUB_ENV
sleep 1; sudo ss -ltnp | grep -E ':(22|2323|5908) ' || true
