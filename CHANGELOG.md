# 변경 기록

이 파일은 [Keep a Changelog 1.1.0](https://keepachangelog.com/ko/1.1.0/) 형식이고 버전은 [시맨틱 버전](https://semver.org/lang/ko/)입니다. 쓰는 규칙은 [작업 지침](AGENTS.md#버전과-변경-기록)에 있습니다.

## [Unreleased]

## [0.4.0] - 2026-12-09

### 변경

- (호환 깨짐) `KeyedSingleFlight`와 `SingleFlight`를 내부 `SupervisorJob` 없이 리더 코루틴에서 직접 실행하는 구조적 리더 승계 방식으로 바꿉니다. 리더가 취소되면 리더의 `finally` 정리가 끝난 뒤 남은 대기자가 새 리더로 겹침 없이 이어받으므로, 고아 코루틴과 정리 중첩과 컨텍스트 유실이 사라집니다.
- (호환 깨짐) `SerialRunner`가 중복 `run()` 호출과 종료 후 재호출을 `IllegalStateException`으로 거부하고, `handler`의 치명적 `Error`를 삼키지 않고 대기 명령을 취소한 뒤 전파합니다.
- `retryWithBackoff`가 치명적 `Error`와 비-타임아웃 `CancellationException`을 `shouldRetry`에 넘기지 않고 즉시 전파하며, 수집자가 살아 있을 때 업스트림 `TimeoutCancellationException`은 `shouldRetry`로 선택 재시도할 수 있게 개선합니다.
- `tickerFlow` KDoc에 고정 지연(fixed-delay) 동작을 명시합니다.
- SingleFlight의 구조적 동시성 설계 결정을 [ADR-0001](docs/architecture/ADR-0001-SINGLE-FLIGHT-STRUCTURED-CONCURRENCY.md)에 기록합니다.

### 수정

- iOS `InternalLock`을 `NSLock`에서 `NSRecursiveLock`으로 바꿔 JVM `synchronized`와 재진입 의미론을 통일합니다.
- `SerialRunner`의 `Channel.UNLIMITED` 비차단 fast-path에서 취소된 `submit`과 취소된 `run` 루프가 명령을 추가 처리하지 않도록 `ensureActive()` 경계를 보강합니다.

```kotlin
// 0.3.0: 리더 A가 취소돼도 숨은 SupervisorJob에서 A의 블록이 계속 실행되고,
// 전원 취소 시 정리 완료를 기다리지 않고 반환했습니다.
val singleFlight = KeyedSingleFlight<String, String>()
val value = singleFlight.joinOrRun("key") { fetch() }

// 0.4.0: 시그니처는 같고, 리더 A가 취소되면 A의 정리 완료 후 대기자 B가
// 자신의 코루틴 컨텍스트에서 fetch()를 이어받아 실행합니다.
val singleFlight = KeyedSingleFlight<String, String>()
val value = singleFlight.joinOrRun("key") { fetch() }
```

## [0.3.0] - 2026-12-09

### 추가

- 같은 키 또는 단일 단위로 들어오는 동시 요청을 하나의 진행 중 실행으로 합류하는 `KeyedSingleFlight`와 `SingleFlight`를 추가합니다.
- `CoroutineScope` 생성자 주입 없이 명령을 도착 순서대로 직렬 처리하는 `SerialRunner`를 추가합니다.
- `retryWhen` 기반 지수 백오프 재시도 연산자 `retryWithBackoff`를 추가합니다.
- 지정한 초기 지연과 간격으로 `Unit`을 방출하는 콜드 Flow `tickerFlow`를 추가합니다.
- Publish 워크플로에 `macos-latest` 기반 `verify-ios` 검증 단계를 추가해 iOS 시뮬레이터 테스트 통과 뒤에만 게시합니다.

### 변경

- `kotlinx-coroutines-core`와 `kotlinx-coroutines-test` 버전을 `1.10.2`로 올립니다.
- `withSourcesJar()`를 최상위 `kotlin` 블록으로 옮겨 모든 대상 변형에 소스 JAR를 함께 게시합니다.
- `flatMapLatestUnbuffered`의 내부 버퍼 지정을 `Channel.RENDEZVOUS`로 명시하고 경계 테스트를 확장합니다.

### 수정

- README의 GitHub Packages 저장소 필터 예시를 KMP 대상 변형 좌표까지 포함하도록 `includeModuleByRegex`로 고칩니다.

## [0.2.0] - 2026-12-07

### 변경

- Kotlin Multiplatform으로 전환하여 JVM과 함께 iosArm64, iosSimulatorArm64 변형을 게시합니다.
- 좌표 `com.lifemash:lifemash-coroutines`는 그대로이며, JVM 소비자는 Gradle 모듈 메타데이터로 jvm 변형을 받습니다.
- `flatMapLatestUnbuffered`의 동작과 공개 API는 바뀌지 않으며, 테스트는 commonTest로 옮겨 JVM과 iOS 시뮬레이터에서 실행합니다.

## [0.1.0] - 2026-10-24

### 추가

- 출력 버퍼 없이 내부 Flow를 전환하는 `flatMapLatestUnbuffered`를 제공합니다.
- 취소와 역압 동작 테스트, GitHub Packages 게시 구성을 추가합니다.

[Unreleased]: https://github.com/LifeMash-app/lifemash-coroutines/compare/v0.4.0...HEAD
[0.4.0]: https://github.com/LifeMash-app/lifemash-coroutines/compare/v0.3.0...v0.4.0
[0.3.0]: https://github.com/LifeMash-app/lifemash-coroutines/compare/v0.2.0...v0.3.0
[0.2.0]: https://github.com/LifeMash-app/lifemash-coroutines/compare/v0.1.0...v0.2.0
[0.1.0]: https://github.com/LifeMash-app/lifemash-coroutines/releases/tag/v0.1.0
