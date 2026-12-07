# 변경 기록

이 파일은 [Keep a Changelog 1.1.0](https://keepachangelog.com/ko/1.1.0/) 형식이고 버전은 [시맨틱 버전](https://semver.org/lang/ko/)입니다. 쓰는 규칙은 [작업 지침](AGENTS.md#버전과-변경-기록)에 있습니다.

## [Unreleased]

## [0.2.0] - 2026-12-07

### 변경

- Kotlin Multiplatform으로 전환하여 JVM과 함께 iosArm64, iosSimulatorArm64 변형을 게시합니다.
- 좌표 `com.lifemash:lifemash-coroutines`는 그대로이며, JVM 소비자는 Gradle 모듈 메타데이터로 jvm 변형을 받습니다.
- `flatMapLatestUnbuffered`의 동작과 공개 API는 바뀌지 않으며, 테스트는 commonTest로 옮겨 JVM과 iOS 시뮬레이터에서 실행합니다.

## [0.1.0] - 2026-10-24

### 추가

- 출력 버퍼 없이 내부 Flow를 전환하는 `flatMapLatestUnbuffered`를 제공합니다.
- 취소와 역압 동작 테스트, GitHub Packages 게시 구성을 추가합니다.

[Unreleased]: https://github.com/LifeMash-app/lifemash-coroutines/compare/v0.2.0...HEAD
[0.2.0]: https://github.com/LifeMash-app/lifemash-coroutines/compare/v0.1.0...v0.2.0
[0.1.0]: https://github.com/LifeMash-app/lifemash-coroutines/releases/tag/v0.1.0
