# Room EQ package build.
#
# Default: produce RoomEq-debug.apk in the repository root.
# Prefer the Podman image when `podman` is on PATH. Otherwise require a local
# JDK and Android SDK (see README.md).

.PHONY: apk test assemble image gradle-apk clean help

ROOT := $(abspath $(dir $(lastword $(MAKEFILE_LIST))))
APK_SRC := $(ROOT)/app/build/outputs/apk/debug/app-debug.apk
APK_OUT := $(ROOT)/RoomEq-debug.apk
IMAGE := android-roomeq-dev
GRADLE := $(ROOT)/gradlew
PODMAN := $(shell command -v podman 2>/dev/null)

ifeq ($(PODMAN),)
GRADLE_CMD = $(GRADLE)
else
GRADLE_CMD = $(ROOT)/docker/roomeq-gradle
endif

help:
	@echo "make            Build RoomEq-debug.apk (default)"
	@echo "make apk        Same as the default"
	@echo "make test       Run :measure:test and :app:testDebugUnitTest"
	@echo "make assemble   Assemble the debug APK without copying it"
	@echo "make image      Build the android-roomeq-dev Podman image"
	@echo "make gradle-apk Host Gradle only (no Podman)"
	@echo "make clean      Remove Gradle outputs and RoomEq-debug.apk"

apk: $(APK_OUT)

$(APK_OUT): assemble
	cp -f "$(APK_SRC)" "$(APK_OUT)"

assemble: $(if $(PODMAN),image,)
	$(GRADLE_CMD) --no-daemon :app:assembleDebug

test: $(if $(PODMAN),image,)
	$(GRADLE_CMD) --no-daemon :measure:test :app:testDebugUnitTest

image:
	$(PODMAN) build --target toolchain -t $(IMAGE) "$(ROOT)"

gradle-apk:
	$(GRADLE) --no-daemon :app:assembleDebug
	cp -f "$(APK_SRC)" "$(APK_OUT)"

clean:
	$(GRADLE) --no-daemon clean
	rm -f "$(APK_OUT)"
