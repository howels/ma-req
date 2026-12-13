# Room EQ Android toolchain and package build for Podman (and Docker).
#
# Targets:
#   toolchain (default)  Immutable local image: JDK 21, Android SDK 35, Gradle 8.11.1.
#   build                Compile tests and the debug APK inside the image.
#   export               The debug APK alone, for `podman build --target export -o .`
#
# Build the toolchain image once and keep it:
#   podman build -t android-roomeq-dev .
#
# JDK, Android SDK, and Gradle live in the image layers. Local builds use a
# persistent container (`docker/roomeq-gradle`) so the Gradle daemon and
# ANDROID_HOME stay across runs. Only the source tree is bind-mounted.
#
# One-shot package into the current directory:
#   podman build --target export -o type=local,dest=. .

FROM docker.io/library/eclipse-temurin:21-jdk-jammy AS sdk

ARG ANDROID_CMDTOOLS=11076708
ARG ANDROID_PLATFORM=35
ARG ANDROID_BUILD_TOOLS=35.0.0
# AGP 8.7 still requests Build-Tools 34 for some tasks. Install it in the
# image so a container run does not call sdkmanager.
ARG ANDROID_BUILD_TOOLS_AGP=34.0.0

ENV ANDROID_HOME=/opt/android-sdk \
    ANDROID_SDK_ROOT=/opt/android-sdk \
    JAVA_HOME=/opt/java/openjdk \
    GRADLE_USER_HOME=/opt/gradle-home \
    LANG=C.UTF-8

ENV PATH="${PATH}:${ANDROID_HOME}/cmdline-tools/latest/bin:${ANDROID_HOME}/platform-tools:${ANDROID_HOME}/build-tools/${ANDROID_BUILD_TOOLS}"

RUN apt-get update \
    && apt-get install -y --no-install-recommends curl unzip ca-certificates git \
    && rm -rf /var/lib/apt/lists/*

RUN mkdir -p "${ANDROID_HOME}/cmdline-tools" \
    && curl -fsSL -o /tmp/cmdline-tools.zip \
        "https://dl.google.com/android/repository/commandlinetools-linux-${ANDROID_CMDTOOLS}_latest.zip" \
    && unzip -q /tmp/cmdline-tools.zip -d "${ANDROID_HOME}/cmdline-tools" \
    && mv "${ANDROID_HOME}/cmdline-tools/cmdline-tools" "${ANDROID_HOME}/cmdline-tools/latest" \
    && rm /tmp/cmdline-tools.zip

# Pre-accept the licences the project needs so sdkmanager stays non-interactive.
RUN mkdir -p "${ANDROID_HOME}/licenses" \
    && printf '%s\n' \
        '24333f8a63b6825ea9c5514f83c2829b004d1fee' \
        > "${ANDROID_HOME}/licenses/android-sdk-license" \
    && printf '%s\n' \
        '84831b9409646a918e30573bab4c9c91346d8abd' \
        > "${ANDROID_HOME}/licenses/android-sdk-preview-license" \
    && printf '%s\n' \
        'd56f5187479451eabf01fb78af6dfcb131a6481e' \
        '24333f8a63b6825ea9c5514f83c2829b004d1fee' \
        > "${ANDROID_HOME}/licenses/android-sdk-arm-dbt-license"

RUN sdkmanager --update \
    && sdkmanager \
        "platforms;android-${ANDROID_PLATFORM}" \
        "build-tools;${ANDROID_BUILD_TOOLS}" \
        "build-tools;${ANDROID_BUILD_TOOLS_AGP}" \
        "platform-tools"

COPY docker/entrypoint.sh /usr/local/bin/roomeq-entrypoint
RUN chmod 755 /usr/local/bin/roomeq-entrypoint

WORKDIR /workspace

# Install Gradle into the image via the project wrapper, once.
# GRADLE_USER_HOME stays in the image; later container runs do not download it.
FROM sdk AS deps
ARG GRADLE_VERSION=8.11.1
COPY gradle gradle
COPY gradlew settings.gradle.kts build.gradle.kts gradle.properties ./
COPY app/build.gradle.kts app/build.gradle.kts
COPY measure/build.gradle.kts measure/build.gradle.kts
RUN printf 'sdk.dir=%s\n' "${ANDROID_HOME}" > local.properties \
    && chmod +x gradlew \
    && ./gradlew --no-daemon --version \
    && ./gradlew --no-daemon help \
    && test -d "${GRADLE_USER_HOME}/wrapper/dists" \
    && find "${GRADLE_USER_HOME}/wrapper/dists" -name "gradle-${GRADLE_VERSION}-bin" -type d | grep -q .

# Compile inside the image.
FROM deps AS build
COPY . /workspace
WORKDIR /workspace
RUN printf 'sdk.dir=%s\n' "${ANDROID_HOME}" > local.properties \
    && chmod +x gradlew \
    && ./gradlew --no-daemon :measure:test :app:assembleDebug \
    && cp app/build/outputs/apk/debug/app-debug.apk /workspace/RoomEq-debug.apk

# Slim stage used with: podman build --target export -o type=local,dest=.
FROM docker.io/library/busybox:1.36 AS export
COPY --from=build /workspace/RoomEq-debug.apk /RoomEq-debug.apk

# Default image: JDK, Android SDK, Gradle. Keep this tag. Local work uses
# a long-lived container from it; do not discard that container between builds.
FROM deps AS toolchain
ENTRYPOINT ["/usr/local/bin/roomeq-entrypoint"]
CMD ["sleep", "infinity"]
