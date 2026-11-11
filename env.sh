# Future Me build environment (reuses the DocuSmart toolchain read-only; own Gradle home).
export FM=$HOME/RJ/SyncBeat
export TC=$HOME/RJ/DocuSmart/toolchain
export JAVA_HOME=$TC/jdk-21.0.13+9
export ANDROID_HOME=$TC/android-sdk
export ANDROID_SDK_ROOT=$ANDROID_HOME
export GRADLE_USER_HOME=$FM/.gradle-home
export ANDROID_USER_HOME=$FM/.android-user-home
export PATH=$JAVA_HOME/bin:$TC/gradle-9.8.2/bin:$ANDROID_HOME/cmdline-tools/latest/bin:$ANDROID_HOME/platform-tools:$PATH
