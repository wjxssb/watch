# Build environment for OpenCode Watch (source this file).
# Where the toolchain lives (docs/INSTALL.md lists the versions); override OCW_OPT to use another place.
export OCW_OPT="${OCW_OPT:-$HOME/.local/opt}"
export JAVA_HOME="$OCW_OPT/jdk-17"
export ANDROID_HOME="$OCW_OPT/android-sdk"
export ANDROID_SDK_ROOT="$ANDROID_HOME"
export ANDROID_NDK_HOME="$ANDROID_HOME/ndk/28.2.13676358"
export GOPATH="$OCW_OPT/gopath"
export GOFLAGS=-modcacherw
export PATH="$JAVA_HOME/bin:$OCW_OPT/go/bin:$GOPATH/bin:$ANDROID_HOME/cmdline-tools/latest/bin:$ANDROID_HOME/platform-tools:$ANDROID_HOME/emulator:$PATH"
