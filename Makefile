# Room EQ package build.
#
# Default: produce RoomEq-debug.apk in the repository root.
# Prefer the persistent Podman container when `podman` is on PATH. Otherwise
# require a local JDK and Android SDK (see README.md).

.PHONY: apk test assemble image gradle-apk clean help dev-up dev-shell dev-down

ROOT := $(abspath $(dir $(lastword $(MAKEFILE_LIST))))
APK_SRC := $(ROOT)/app/build/outputs/apk/debug/app-debug.apk
APK_OUT := $(ROOT)/RoomEq-debug.apk
IMAGE := android-roomeq-dev
CONTAINER := android-roomeq-dev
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
	@echo "make image      Rebuild android-roomeq-dev and replace the container"
	@echo "make gradle-apk Host Gradle only (no Podman)"
	@echo "make dev-up     Start the persistent toolchain container"
	@echo "make dev-shell  Shell in that container"
	@echo "make dev-down   Stop and remove that container (keeps the image)"
	@echo "make clean      Remove Gradle outputs and RoomEq-debug.apk"

apk: $(APK_OUT)

$(APK_OUT): assemble
	cp -f "$(APK_SRC)" "$(APK_OUT)"

assemble:
	$(GRADLE_CMD) :app:assembleDebug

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
	cp -f "$(APK_SRC)" "$(APK_OUT)"

clean:
	$(GRADLE_CMD) clean
	rm -f "$(APK_OUT)"
