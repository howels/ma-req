# MA-REQ package build.
#
# Default: produce RoomEq-debug.apk in the repository root.
# Prefer the persistent Podman container when `podman` is on PATH. Otherwise
# require a local JDK and Android SDK (see README.md).

.PHONY: apk release-apk release screenshots test assemble assemble-release image \
	gradle-apk clean help dev-up dev-shell dev-down

ROOT := $(abspath $(dir $(lastword $(MAKEFILE_LIST))))
DEBUG_APK_SRC := $(ROOT)/app/build/outputs/apk/debug/app-debug.apk
RELEASE_APK_SRC := $(ROOT)/app/build/outputs/apk/release/app-release.apk
DEBUG_APK_OUT := $(ROOT)/RoomEq-debug.apk
RELEASE_APK_OUT := $(ROOT)/RoomEq-release.apk
IMAGE := android-roomeq-dev
CONTAINER := android-roomeq-dev
GRADLE := $(ROOT)/gradlew
PODMAN := $(shell command -v podman 2>/dev/null)
SCREENSHOT_PY := $(ROOT)/tools/capture-store-screenshots.py
# Start the AVD when no device is connected (override with SCREENSHOT_START_EMU=0).
SCREENSHOT_START_EMU ?= 1
SCREENSHOT_FLAGS :=
ifeq ($(SCREENSHOT_START_EMU),1)
SCREENSHOT_FLAGS += --start-emulator --stop-emulator
endif

ifeq ($(PODMAN),)
GRADLE_CMD = $(GRADLE)
else
GRADLE_CMD = $(ROOT)/docker/roomeq-gradle
endif

help:
	@echo "make              Build RoomEq-debug.apk (default)"
	@echo "make apk          Same as the default"
	@echo "make release      Store screenshots then RoomEq-release.apk"
	@echo "make release-apk  Build RoomEq-release.apk only"
	@echo "make screenshots  Feature graphic + Fastlane phoneScreenshots on the AVD"
	@echo "make test         Run :measure:test and :app:testDebugUnitTest"
	@echo "make assemble     Assemble the debug APK without copying it"
	@echo "make assemble-release  Assemble the release APK without copying it"
	@echo "make image        Rebuild android-roomeq-dev and replace the container"
	@echo "make gradle-apk   Host Gradle only (no Podman)"
	@echo "make dev-up       Start the persistent toolchain container"
	@echo "make dev-shell    Shell in that container"
	@echo "make dev-down     Stop and remove that container (keeps the image)"
	@echo "make clean        Remove Gradle outputs and root APKs"

apk: $(DEBUG_APK_OUT)

release: screenshots release-apk

release-apk: $(RELEASE_APK_OUT)

screenshots:
	python3 "$(ROOT)/tools/render-feature-graphic.py"
	python3 "$(SCREENSHOT_PY)" $(SCREENSHOT_FLAGS)

$(DEBUG_APK_OUT): assemble
	cp -f "$(DEBUG_APK_SRC)" "$(DEBUG_APK_OUT)"

$(RELEASE_APK_OUT): assemble-release
	cp -f "$(RELEASE_APK_SRC)" "$(RELEASE_APK_OUT)"

assemble:
	$(GRADLE_CMD) :app:assembleDebug

assemble-release:
	$(GRADLE_CMD) :app:assembleRelease

test:
	$(GRADLE_CMD) :measure:test :app:testDebugUnitTest

image:
	$(PODMAN) build --target toolchain -t $(IMAGE) "$(ROOT)"
	$(PODMAN) rm -f $(CONTAINER) >/dev/null 2>&1 || true

dev-up:
	$(GRADLE_CMD) --version

dev-shell:
	$(PODMAN) exec -it -w /workspace $(CONTAINER) bash

dev-down:
	$(PODMAN) rm -f $(CONTAINER) >/dev/null 2>&1 || true

gradle-apk:
	$(GRADLE) --no-daemon :app:assembleDebug
	cp -f "$(DEBUG_APK_SRC)" "$(DEBUG_APK_OUT)"

clean:
	$(GRADLE_CMD) clean
	rm -f "$(DEBUG_APK_OUT)" "$(RELEASE_APK_OUT)"
