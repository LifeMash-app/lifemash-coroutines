# LifeMash Coroutines

**Android, 서버(JVM), iOS에서 사용하는 Kotlin Multiplatform 코루틴 동시성 및 Flow 확장 라이브러리입니다.** 외부 런타임 의존성은 `kotlinx-coroutines-core`뿐이며, 제품 모델과 Android API에는 의존하지 않습니다.

## 제공 API

| API | 역할 | 주요 경계 |
| --- | --- | --- |
| `Flow.flatMapLatestUnbuffered` | 출력 버퍼 없는 최신 구독 전환 | `Channel.RENDEZVOUS` 역압 |
| `KeyedSingleFlight` | 키별 동시 요청 단일 실행 합류 | 호출자 코루틴에서 실행, 리더 취소 시 정리 후 대기자 승계 |
| `SingleFlight` | 키 없는 동시 요청 단일 실행 합류 | `KeyedSingleFlight` 위임 |
| `SerialRunner` | 도착 순서대로 직렬 실행하는 명령 루프 | 호출자 스코프에서 단일 `run()` 수명 제어, `Error` 전파 |
| `Flow.retryWithBackoff` | 지수 백오프 기반 업스트림 재수집 | 수집 취소와 `Error` 비재시도, 타임아웃은 선택 허용 |
| `tickerFlow` | 고정 지연으로 `Unit`을 방출하는 콜드 Flow | 처리 완료 후 `interval` 대기, 수집 종료 시 중단 |

## 사용

### `flatMapLatestUnbuffered`

![상위 값이 바뀔 때 flatMapLatestUnbuffered의 내부 구독과 소비자](docs/images/readme-flatmaplatest-unbuffered.png)

그림의 가로축은 시간입니다. 상위 값이 A에서 B로 바뀌면 내부 Flow A의 구독을 취소하고, 소비자가 아직 받지 않은 A2는 전달하지 않습니다. 소비자가 처리 중인 A1은 취소하지 않으며, B1은 소비자가 A1 처리를 마칠 때까지 기다렸다가 전달됩니다.

```kotlin
import com.lifemash.coroutines.flatMapLatestUnbuffered

val calendar = accountFlow.flatMapLatestUnbuffered { account ->
    repository.observeCalendar(account.id)
}
```

구현은 `flatMapLatest(transform).buffer(Channel.RENDEZVOUS)`입니다.

- **상위 값이 바뀌면 이전 내부 구독을 취소하고 새 구독으로 전환함**
- **출력 버퍼가 0이라 소비자가 다음 값을 받을 때까지 emit이 일시 중단됨**
- **이미 전달한 값은 처리 완료를 기다리지도, 처리를 취소하지도 않음**
- **같은 내부 Flow의 값을 버리지 않음**<br>`conflate()`는 같은 내부 Flow의 중간 값을 버리지만 이 함수는 버리지 않습니다
- **뒤에 붙인 연산자가 출력 전달 동작을 바꿀 수 있음**<br>`buffer`, `conflate` 등이 해당합니다

### `KeyedSingleFlight`와 `SingleFlight`

동시 토큰 갱신이나 공유 새로고침처럼 진행 중인 같은 작업의 결과로 합류해야 할 때 사용합니다.

```kotlin
import com.lifemash.coroutines.KeyedSingleFlight
import com.lifemash.coroutines.SingleFlight

val tokenRefresh = SingleFlight<String>()
val accessToken = tokenRefresh.joinOrRun { api.refreshToken() }

val userSync = KeyedSingleFlight<String, UserProfile>()
val profile = userSync.joinOrRun(userId) { api.fetchProfile(userId) }
```

- **같은 키의 동시 호출은 진행 중인 실행 하나를 공유함**<br>서로 다른 키는 기다리지 않고 동시에 실행됩니다
- **내부 `CoroutineScope`나 `SupervisorJob` 없이 리더 코루틴에서 직접 실행함**<br>호출자의 `CoroutineContext`와 구조적 동시성이 그대로 유지되며 고아 코루틴이 남지 않습니다
- **취소와 승계 경계를 정리 완료 순서로 보장함**<br>대기자만 취소되면 리더의 실행은 계속되고, 리더가 취소되면 리더의 `finally` 정리가 끝난 뒤 남은 대기자가 새 리더로 겹침 없이 이어받습니다. 리더 취소와 무관하게 단일 요청을 유지해야 하는 장기 세션 작업은 별도의 수명 소유 경계를 씁니다
- **예외와 내부 `TimeoutCancellationException` 실패 시 슬롯을 비움**<br>리더가 살아 있는 상태에서 발생한 실패는 대기 중인 모든 호출자에게 전달되며, 다음 호출은 새 실행을 시작합니다

### `SerialRunner`

알림 예약과 해제처럼 도착 순서대로 빠짐없이 직렬 처리해야 하는 명령 흐름에 사용합니다. 생성자로 `CoroutineScope`를 받지 않고, 호출자가 `run()`을 실행하는 스코프가 수명을 정합니다.

```kotlin
import com.lifemash.coroutines.SerialRunner

val runner = SerialRunner<ReminderCommand, Unit>()

// 상위 수명 경계에서 실행합니다.
val job = scope.launch {
    runner.run(onDroppedError = { logger.warn(it) }) { command ->
        applyCommand(command)
    }
}

// 결과를 기다릴 때는 submit, 동기 진입점에서는 trySend를 씁니다.
runner.submit(ReminderCommand.Sync)
runner.trySend(ReminderCommand.Refresh)
```

- **명령을 FIFO 순서로 겹치지 않고 하나씩 처리함**<br>단일 `Channel` 루프로 순서를 고정하며, `run()`을 중복 호출하거나 종료 후 다시 호출하면 `IllegalStateException`을 던집니다
- **일반 `Exception`만 격리하고 치명적 `Error`는 전파함**<br>`submit`의 `Exception`은 호출자에게 전달하고 `trySend`의 `Exception`은 `onDroppedError`로 넘기며, `Error`는 루프를 종료하고 대기 명령을 취소한 뒤 전파합니다
- **`run()`이 취소되면 채널을 닫고 남은 `submit` 대기자를 모두 취소함**<br>종료 뒤 `trySend`는 `false`를 반환합니다

### `retryWithBackoff`

일시적인 오류로 실패한 콜드 Flow를 지수 백오프 간격으로 다시 수집할 때 사용합니다.

```kotlin
import com.lifemash.coroutines.retryWithBackoff
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

val data = sourceFlow.retryWithBackoff(
    maxAttempts = 3,
    initialDelay = 200.milliseconds,
    maxDelay = 2.seconds,
    factor = 2.0,
    shouldRetry = { it is TransientException },
)
```

- **지연 시간은 `initialDelay * factor^attempt`를 `maxDelay` 이하로 제한해 계산함**
- **수집 코루틴 취소와 치명적 `Error`는 재시도하지 않고 즉시 전파함**<br>기본 `shouldRetry`는 `CancellationException`을 제외한 `Exception`만 재시도하며, 업스트림 내부 `TimeoutCancellationException`은 `shouldRetry`에서 명시적으로 허용할 때만 재시도합니다
- **잘못된 인자 범위는 호출 시점에 `IllegalArgumentException`으로 거부함**

### `tickerFlow`

주기적 갱신이나 폴링처럼 일정 간격으로 신호가 필요한 콜드 Flow에 사용합니다.

```kotlin
import com.lifemash.coroutines.tickerFlow
import kotlin.time.Duration.Companion.seconds

val heartbeat = tickerFlow(interval = 30.seconds, initialDelay = 5.seconds)
```

- **`initialDelay` 이후 첫 `Unit`을 방출하고 이전 처리 완료 뒤 `interval`마다 반복 방출함**<br>고정 지연(fixed-delay) 방식으로 동작합니다
- **콜드 Flow이므로 수집자가 취소하거나 종료하면 타이머도 즉시 멈춤**

## 의존성

GitHub Packages에서 받으며, 읽기 자격은 저장소 파일에 적지 않습니다.

```kotlin
implementation("com.lifemash:lifemash-coroutines:0.4.0")
```

KMP 모듈은 commonMain에 같은 좌표를 추가하면 jvm, iosArm64, iosSimulatorArm64 변형을 자동으로 고릅니다. JVM 전용 프로젝트도 같은 좌표를 그대로 씁니다.

Gradle 저장소 설정에 다음을 추가합니다.

```kotlin
maven {
    name = "LifeMashPackages"
    url = uri("https://maven.pkg.github.com/LifeMash-app/lifemash-coroutines")
    credentials {
        username = providers.gradleProperty("lifemashPackagesUser")
            .orElse(providers.environmentVariable("LIFEMASH_PACKAGES_USER")).orNull
        password = providers.gradleProperty("lifemashPackagesToken")
            .orElse(providers.environmentVariable("LIFEMASH_PACKAGES_TOKEN")).orNull
    }
    content {
        includeModuleByRegex("com\\.lifemash", "lifemash-coroutines(-.+)?")
    }
}
```

로컬에서는 사용자 Gradle 설정이나 환경 변수로 읽기 자격을 제공하며, GitHub Packages 공식 문서는 `read:packages` 권한의 PAT(classic)을 안내합니다. 소비 저장소의 CI에는 이 패키지에 접근할 수 있는 자격이 필요하고, 다른 저장소의 기본 `GITHUB_TOKEN`에 접근 권한이 있다고 가정하지 않습니다.

## 빌드와 검증

JDK 21에서 `./gradlew check assemble`을 실행합니다. 대상은 jvm, iosArm64, iosSimulatorArm64입니다. macOS에서는 JVM과 iOS 시뮬레이터 테스트가 모두 실행되고, Linux에서는 JVM 테스트를 실행하며 iOS klib은 크로스 컴파일합니다.

| 항목 | 버전 |
| --- | --- |
| 빌드 JDK | 21 |
| JVM 바이트코드 대상 | 17 |
| Kotlin | 2.3.0 |
| kotlinx.coroutines | 1.10.2 |

지금 Android 프로젝트와 같은 기준이며, iOS 외의 Kotlin/Native 대상, Kotlin/JS와 더 낮은 Kotlin 컴파일러 호환성은 검증 범위가 아닙니다.

## 릴리스

버전 태그를 게시하면 Publish workflow가 macOS에서 iOS 시뮬레이터 테스트를 먼저 통과한 뒤 GitHub Packages에 올리며, 이미 게시한 버전은 덮어쓰지 않습니다.

1. `gradle.properties`의 버전과 [변경 기록](CHANGELOG.md)을 갱신합니다
2. `./gradlew clean check assemble publishToMavenLocal`로 검증합니다
3. main에 반영한 커밋에 `v0.4.0`처럼 프로젝트 버전과 같은 태그를 게시합니다
4. Publish workflow가 `verify-ios`와 JVM 검증을 실행한 뒤 같은 저장소의 `GITHUB_TOKEN`으로 루트, jvm, iosArm64, iosSimulatorArm64 변형을 모두 GitHub Packages에 게시합니다
5. 배포 버전을 실제 소비 프로젝트에서 내려받아 빌드합니다

문제가 있으면 소비 프로젝트의 의존성을 이전에 검증한 버전으로 되돌리고 수정 버전을 발행합니다.

## 참고

- [Canon 이펙티브 코루틴 플로우](../canon/guides/kotlin/000-effective-coroutines-flow.md)
- [flatMapLatest](https://kotlinlang.org/api/kotlinx.coroutines/kotlinx-coroutines-core/kotlinx.coroutines.flow/flat-map-latest.html)
- [buffer와 연산자 결합](https://kotlinlang.org/api/kotlinx.coroutines/kotlinx-coroutines-core/kotlinx.coroutines.flow/buffer.html)
- [GitHub Gradle 레지스트리](https://docs.github.com/en/packages/working-with-a-github-packages-registry/working-with-the-gradle-registry)
