#!/bin/bash
# Build libbox.aar (sing-box Android library) from official source.
# sing-box v1.14.8 (latest stable), Go 1.27.5, gomobile.
set -x
cd "$(dirname "$0")"
# build_libbox insists on OpenJDK 17 exactly.
export PATH=$HOME/go-sdk/bin:$HOME/jdk-17/bin:$PATH
export JAVA_HOME=$HOME/jdk-17
export GOPATH=$HOME/go-work
export GOCACHE=$HOME/go-work/cache
export GOPROXY=https://proxy.golang.org,direct
# /tmp is a 512MB tmpfs on this VM; gomobile needs far more scratch space.
mkdir -p $HOME/go-work/tmp
export TMPDIR=$HOME/go-work/tmp
export GOTMPDIR=$HOME/go-work/tmp
export ANDROID_NDK_HOME=$HOME/Android/Sdk/ndk/30.0.16248370
export CGO_ENABLED=1

if [ ! -x "$HOME/go-sdk/bin/go" ]; then
  curl -sL -o go.tar.gz https://go.dev/dl/go1.27.5.linux-amd64.tar.gz || exit 1
  mkdir -p "$HOME/go-sdk"
  tar -C "$HOME/go-sdk" --strip-components=1 -xzf go.tar.gz || exit 1
fi
go version

if [ ! -d sing-box ]; then
  git clone --depth 1 --branch v1.14.8 https://github.com/SagerNet/sing-box.git || exit 1
fi
cd sing-box

export PATH=$GOPATH/bin:$PATH

# Upstream flow: lib_install puts the sagernet gomobile fork (v0.1.13) in
# GOPATH/bin; build_libbox drives that fork, not upstream gomobile.
make lib_install || exit 1
# build_libbox builds a main variant (API 24) and a legacy variant (API 21).
# This VM has no android-21 platform package, so the legacy variant fails
# after the main libbox.aar is complete; tolerate that specific failure.
make lib_android || true
test -s libbox.aar || exit 1
ls -la *.aar
cp -v libbox.aar ../libbox.aar 2>/dev/null || cp -v */libbox.aar ../libbox.aar 2>/dev/null || find . -name "libbox.aar" -exec cp -v {} ../ \;
ls -la ../libbox.aar
