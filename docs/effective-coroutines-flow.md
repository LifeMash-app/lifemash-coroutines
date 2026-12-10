# 이펙티브 코루틴 플로우

**코루틴과 Flow의 수명, 종료 조건, 오류 전파와 취소는 사람의 주의력이 아니라 구조로 표현합니다.**

## 0. 바탕이 되는 원리

이 문서는 [LifeMash 공통 설계 원칙](../../planning/docs/principles/README.md)의 `P-01`(단일 진실 공급원과 단방향 상태 파생)과 `P-02`(수명, 취소, 타이밍의 구조화)를 코루틴과 Flow에서 구현하는 기준입니다. 이 원칙에 따라 공유 가변 변수와 수동 플래그 대신 불변 상태 흐름과 연산자를 쓰고, 수동 `Job` 취소나 임의 지연 대신 스코프 계층과 수집 수명에 정리를 맡깁니다.

`launch`로 작업을 띄우고 `Job`을 직접 취소하는 방식에 익숙해지면 Flow를 다룰 때도 같은 습관이 남습니다. 코루틴과 Flow는 작업이 언제 끝나고, 실패가 어디로 전파되며, 취소할 때 어떤 하위 작업이 함께 멈추는지를 코드 구조만으로 드러내기 위해 설계되었습니다.

- **연산자 계약은 조합해도 유지됨**<br>표준 연산자는 다운스트림 수집이 끝나면 업스트림 구독도 끝나도록 구현되어 있어서, 연산자를 여러 개 이어 붙여도 같은 보장이 이어집니다.
- **수동 조립은 매번 안전성을 다시 증명해야 함**<br>`launch`, `CompletableDeferred`, 공유 가변 변수로 흐름을 직접 조립하면 실행 순서와 정리 순서를 주석으로 설명해야 하고, 이후 코드를 고치는 사람이 그 전제를 놓치기 쉽습니다.

---

## 1장. 수명

동시성 버그의 상당수는 끝났어야 할 작업이 계속 돌거나, 아직 필요한 작업이 먼저 끝나는 데서 생깁니다. 작업의 수명을 스코프와 수집에 맡기면 이 문제를 구조로 막을 수 있습니다.

### 항목 1. 코루틴의 수명은 스코프가 정하게 합니다

스레드나 콜백에서는 작업을 띄운 쪽이 종료와 정리를 직접 챙겨야 하지만, 코루틴은 `Job` 계층으로 부모와 자식의 수명을 묶어 구조적 동시성을 보장합니다.

- **하위 작업은 부모 스코프 안에서 실행해 부모와 함께 끝나게 함**<br>부모는 자식이 모두 끝나야 종료되고, 부모를 취소하면 자식도 취소되며, 자식이 실패하면 부모로 전파됩니다. `coroutineScope` 블록이 반환한 시점에는 그 안의 하위 작업이 모두 끝난 상태가 보장됩니다.
- **`CoroutineScope`를 생성자로 주입받아 `init`이나 일반 메서드에서 `launch`를 띄우지 않음**<br>객체를 생성한 것만으로 백그라운드 코루틴이 시작되면 호출자가 실행 시작과 취소, 완료 시점을 제어할 수 없고, 실패를 돌려줄 경로가 없어 예외를 삼키게 됩니다. 장기 실행 객체는 `suspend fun run()`을 노출해 상위 조립 경계 한곳에서 수명을 열고 닫게 합니다.

```kotlin
// 피해야 하는 형태
class PushRuntime(private val scope: CoroutineScope) {
    init {
        scope.launch { observeSession() }
    }

    fun refresh() {
        scope.launch { register() }
    }
}
```

```kotlin
// 권장하는 형태: 수명은 호출자가 정하고, 런타임은 suspend fun run()으로 흐름만 선언함
class PushRuntime(private val sessions: Flow<SessionState>) {
    private val refreshTriggers = MutableStateFlow(0L)

    suspend fun run() {
        sessions.collectLatest { session ->
            if (session !is SessionState.Authenticated) return@collectLatest
            refreshTriggers.collect { syncRegistration(session) }
        }
    }

    fun refresh() {
        refreshTriggers.update { serial -> serial + 1L }
    }
}
```

- **`Job`을 필드에 보관해 `cancel()`이나 `cancelAndJoin()`을 직접 호출하지 않음**<br>예외로 함수를 빠져나가는 경로에서 취소가 누락되기 쉽고, 호출부마다 취소 시점이 달라져 같은 작업이 어떤 경로에서는 남고 어떤 경로에서는 사라집니다.
- **`finally` 안에서 `NonCancellable`로 여러 `Job`을 줄지어 정리하지 않음**<br>스코프가 맡아야 할 정리를 손으로 대신하는 형태이며, 정리 줄 순서가 조금만 바뀌어도 자원 누수나 교착이 생깁니다.

### 항목 2. 콜드 Flow는 값이 아니라 실행 방법입니다

콜드 Flow는 생성 시점에 아무 작업도 시작하지 않고, 수집자가 나타날 때마다 블록을 처음부터 실행합니다. 이 성질을 이용하면 자원의 수명을 수집의 수명과 정확히 맞출 수 있습니다.

- **소켓, 위치, 파일, 센서 같은 자원은 `flow`나 `callbackFlow` 안에서 열고 닫음**<br>수집 시작이 자원 열기가 되고 수집 종료나 취소가 자원 닫기가 되므로, 호출부가 `open`과 `close` 짝을 따로 맞출 필요가 없습니다.

```kotlin
fun locationUpdates(client: LocationClient): Flow<Location> {
    return callbackFlow {
        val listener = LocationListener { trySend(it) }
        client.register(listener)
        awaitClose { client.unregister(listener) }
    }
}
```

- **`start`와 `stop`으로 리스너를 관리하고 `MutableStateFlow`로 값을 내보내지 않음**<br>`stop` 호출을 놓치면 화면이 사라져도 리스너가 남고, `start`를 중복 호출했을 때 리스너가 두 번 등록되는 것을 막으려고 별도 상태 플래그가 늘어납니다.
- **별도 `reconnect` 함수를 만들지 않음**<br>콜드 Flow에서는 다시 수집하는 동작이 곧 재연결이며, 따로 만든 재연결 경로는 최초 연결 경로와 조금씩 달라져 버그가 생기기 쉽습니다.

### 항목 3. 최신 요청만 실행할 때는 `flatMapLatest`를 씁니다

검색어, 필터, 선택 항목처럼 입력이 계속 바뀌는 흐름에서는 이전 작업을 멈추는 것뿐 아니라, 이전 작업의 정리가 끝난 뒤에 새 작업을 시작해야 상태와 자원이 충돌하지 않습니다.

![수동 Job 취소와 collectLatest의 취소 및 정리 완료 순서 비교](images/effective-coroutines-cancellation.png)

가로축은 시간입니다. 위쪽의 수동 `Job` 취소는 이전 작업의 정리를 기다리지 않고 새 작업을 시작해 상태 덮어쓰기가 생기지만, 아래쪽의 `collectLatest`와 `flatMapLatest`는 이전 작업의 취소와 정리가 끝난 뒤에 새 작업을 시작합니다.

- **새 입력이 오면 이전 작업을 취소하고 새로 시작하는 흐름은 `flatMapLatest`나 `collectLatest`로 표현함**<br>연산자 내부에서 이전 작업의 취소와 정리 완료 뒤에 새 작업을 시작하는 순서를 보장합니다.

```kotlin
val results: Flow<List<Item>> = queries
    .debounce(300)
    .flatMapLatest { query -> repository.search(query) }
```

- **이전 `Job`을 직접 취소하고 새 `launch`를 대입하지 않음**<br>아래처럼 작성하면 `cancel`이 정리 완료를 기다리지 않아 이전 작업과 새 작업이 같은 자원을 동시에 점유하거나, 늦게 끝난 이전 결과가 새 결과를 덮어쓰며, `job` 변수 자체가 공유 상태가 됩니다.

```kotlin
// 피해야 하는 형태
job?.cancel()
job = scope.launch {
    load(query)
}
```

### 항목 4. 정리는 수집의 끝에 묶습니다

자원을 여는 코드와 닫는 코드가 다른 파일이나 다른 생명주기 콜백에 떨어져 있으면, 여는 쪽을 바꿀 때 닫는 쪽을 놓치기 쉽습니다.

- **반드시 실행해야 하는 정리는 `flow` 안의 `try/finally`, `awaitClose`, `onCompletion`, `use`로 둠**<br>정상 종료, 취소, 예외 어느 경로로 수집이 끝나더라도 정리 코드가 실행됩니다.
- **`NonCancellable`은 취소 뒤에도 끝까지 실행해야 하는 정리용 `suspend` 호출에만 좁게 씀**<br>하위 작업을 기다리려고 `NonCancellable`을 쓰고 있다면 그 작업이 처음부터 부모 스코프 밖에 있다는 뜻이며, 블록 안에서 오래 걸리는 작업이 생기면 화면 종료나 앱 종료가 그만큼 지연됩니다.
- **자원 정리를 `onCleared`나 `onDestroy`에 따로 두지 않음**<br>생명주기 콜백에 정리를 분산시키면 자원을 여는 코드와 닫는 코드의 결합이 끊어져 유지보수가 어려워집니다.

---

## 2장. 상태와 끝나는 조건

수명을 구조에 맡긴 뒤에는 작업이 끝나는 조건과 누적 상태를 공유 변수 대신 연산자로 표현합니다.

### 항목 5. 끝나는 조건은 종료 연산자로 표현합니다

종료 조건이 종료 연산자 한 줄에 모이면 작업이 언제 끝나는지 한곳에서 확인할 수 있습니다.

- **개수, 조건, 시간 기준 종료는 `take`, `takeWhile`, `transformWhile`, `first`, `timeout`으로 씀**<br>종료 연산자가 다운스트림을 끝내면 업스트림 구독이 자동으로 취소됩니다.

```kotlin
val firstValid: Reading = readings
    .filter { it.isValid }
    .timeout(5.seconds)
    .first()
```

- **`CompletableDeferred`로 여러 코루틴 사이에서 완료 신호를 경쟁시키지 않음**<br>신호를 보내는 쪽과 기다리는 쪽이 분리되고, 예외나 취소로 `complete`를 부르지 못하고 빠져나가는 경로가 하나라도 있으면 기다리는 쪽이 영원히 멈춥니다. 스케줄링 순서에 따라 결과가 달라지거나 나머지 코루틴을 수동으로 멈추는 코드가 다시 필요합니다.

### 항목 6. 누적 상태는 `fold`와 `scan`에 둡니다

여러 코루틴이 같은 가변 변수나 리스트를 수정하기 시작하면 동시성 경합과 메모리 가시성 문제가 생깁니다.

- **수집하면서 쌓는 값은 공유 `var`나 `mutableListOf` 대신 최종값은 `fold`, 중간값은 `scan`으로 표현함**<br>한 Flow의 수집은 순차적으로 실행되므로 누산기에 경합이 없고, 누산기를 불변 값으로 두면 상태 전이가 명확해집니다.
- **연산자 내부 상태는 `flow` 블록 안의 지역 변수로 둠**<br>수집마다 새로 만들어지고 수집 종료와 함께 사라지므로, 재시도나 재수집 때 이전 실행의 상태가 남지 않습니다.

```kotlin
val average: Flow<Double> = samples
    .scan(Stats.Empty) { stats, sample -> stats.add(sample) }
    .map { it.mean }
```

- **람다 밖의 가변 상태를 여러 `launch`에서 수정하지 않음**<br>멀티스레드 디스패처로 바뀌는 순간 쓰기 유실이나 `ConcurrentModificationException`이 발생할 수 있고, "join 이후에만 읽으므로 안전하다" 같은 주석에 의존하는 코드는 읽기 위치를 옮기는 순간 깨집니다.

### 항목 7. 동시 입력은 하나의 이벤트 흐름으로 합치고, `Mutex` 대신 동시성 의도를 구조로 표현합니다

데이터 수신, 사용자 취소, 타이머 만료처럼 여러 출처가 동시에 들어올 때 출처마다 `launch`를 띄우면 경합을 막으려고 `Mutex`나 공유 플래그를 덧붙이게 됩니다. `CoroutineScope` 주입과 `Mutex`가 함께 나타나는 코드는 구조적 동시성으로 풀어야 할 문제를 락으로 막고 있다는 신호입니다.

- **여러 입력 출처는 `sealed` 이벤트 타입으로 감싸 `merge`하거나 단일 `Channel` 루프로 처리함**<br>순서 문제가 도착 순서 하나로 단순해지고, 처리 도중에 다른 코루틴이 공유 상태를 바꾸는 경합이 사라집니다.
- **네트워크 I/O나 계정 전환 경로를 `Mutex`로 감싸지 않음**<br>`Mutex`는 대기열을 직렬화할 뿐 이전 작업을 취소하지 못해, 계정이 바뀌어도 낡은 등록 요청이 끝까지 실행된 뒤 사후 검사로 되돌리는 코드가 생깁니다. 동시 새로고침이나 토큰 갱신에 `Mutex`를 쓰면 진행 중인 요청에 합류하지 못하고 2차 중복 요청을 줄 세우게 됩니다.
- **동시 요청이 겹칠 때 필요한 동작을 아래 네 가지 의도로 구분해 구현 수단을 고름**

| 겹치는 요청의 의도 | 권장 수단 | 적용 예 |
| --- | --- | --- |
| 이전 작업을 취소하고 최신 상태로 전환 | `flatMapLatest`, `collectLatest` | 계정 전환, 세션 종료, 검색어 변경 |
| 도착 순서대로 빠짐없이 직렬 실행 | `Channel`, 단일 `run()` 루프 | 알림 예약과 해제, 여러 외부 이벤트 처리 |
| 진행 중인 같은 작업의 결과로 합류 | 단일 실행 합류(`SingleFlight`, `CompletableDeferred`, 완료 상태 대기) | 동시 폐기 드레인, 공유 새로고침, 동시 토큰 갱신 |
| 스코프 없는 변경 명령의 상호 배제 | `Mutex` (좁은 허용 경계) | 취소 불가 멱등성 쓰기 명령 |

- **스코프 없는 단일 실행 합류는 내부 `SupervisorJob`을 숨기지 않고 리더 코루틴에서 직접 실행함**<br>최초 호출자(리더)가 취소되면 `finally` 정리가 끝난 뒤 남은 대기자가 새 리더로 겹침 없이 이어받습니다. 리더가 취소돼도 진행 중인 단일 네트워크 요청을 반드시 유지해야 한다면, 숨은 루트 스코프 대신 상위 수명 경계(`suspend fun run()`이나 세션 소유자)를 명시적으로 둡니다.

- **`Mutex`가 정당한 좁은 경계에는 억지 액터나 커스텀 락을 도입하지 않음**<br>스코프를 소유하지 않는 순수 `suspend` 저장소에서 취소하면 안 되는 멱등성 쓰기 명령을 직렬화해야 할 때는 `Mutex`가 가장 단순합니다. 여기에 백그라운드 `CoroutineScope`와 `Channel`을 억지로 넣거나 `CompletableDeferred`로 락을 재구현하면 수명 복잡도와 가독성 부담만 커집니다. 대신 정적 분석 규칙으로 신규 `Mutex` 도입을 기본 차단하고, 이 경계에 해당하는 파일만 명시적으로 허용합니다.
- **구독 시작 순서가 중요하면 `merge`에 기대지 않고 전용 연산자를 만들어 테스트로 고정함**<br>`merge`는 업스트림 구독 완료 순서를 보장하지 않습니다.

---

## 3장. 예외와 취소

코루틴은 취소도 `CancellationException`이라는 예외로 전달하기 때문에, 모든 예외를 한 번에 잡는 습관이 구조적 동시성을 깨뜨립니다.

### 항목 8. 예외 투명성을 지킵니다

Flow 계약상 다운스트림 수집자가 던진 예외를 업스트림 생산자가 가로채면 안 됩니다.

- **`emit`을 `try/catch`로 감싸지 않고 업스트림 예외는 `catch` 연산자로 받음**<br>`emit`을 `try/catch`로 감싸면 소비자가 던진 예외나 `first`, `take`가 조기 종료를 위해 던지는 내부 예외까지 생산자가 가로채어 런타임에 예외 투명성 위반으로 실패합니다.

```kotlin
// 피해야 하는 형태
flow {
    try {
        emit(load())
    } catch (error: Exception) {
        emit(fallback)
    }
}
```

### 항목 9. 실패는 상태로, 재시도는 재구독으로 처리합니다

화면 입장에서는 로딩, 성공, 실패가 모두 표시해야 할 상태이며, 콜드 Flow는 다시 수집하는 것만으로 자원을 새로 열어 처음부터 실행할 수 있습니다.

- **화면에 표시할 실패는 `catch`에서 상태 값으로 바꾸고, 재시도는 `retryWhen`으로 업스트림을 다시 수집함**<br>다시 시도할 수 있는 실패를 예외 타입으로 구분해 나머지는 그대로 전파합니다.

```kotlin
val state: Flow<UiState> = repository.load()
    .map<Data, UiState> { UiState.Loaded(it) }
    .retryWhen { cause, attempt ->
        if (cause !is IOException || attempt >= 3) return@retryWhen false
        delay(1.seconds * (attempt + 1))
        true
    }
    .catch { emit(UiState.Failed(it)) }
    .onStart { emit(UiState.Loading) }
```

- **`while` 루프와 `try/catch`로 직접 재시도하지 않음**<br>재시도 대상과 포기 대상이 `catch` 안에 섞이고, 카운터 같은 외부 상태가 재시도 사이에 남으며, `Exception`을 넓게 잡는 순간 취소까지 재시도 대상이 됩니다.
- **실패를 별도 `errorFlow`나 콜백으로 분리해 내보내지 않음**<br>성공 값과 실패 알림이 두 경로로 갈라지면 소비자 쪽에서 도착 순서가 엇갈립니다.

### 항목 10. 취소는 실패가 아니며, `ensureActive`는 경계에만 씁니다

실패는 작업이 잘못 끝난 상태이고, 취소는 그 작업이 더 이상 필요 없어 중단된 상태입니다. 두 가지를 같은 `catch`에서 다루거나, 상위 호출부가 취소를 결함처럼 여기고 `ensureActive()`를 곳곳에 덧대면 취소 계약이 흐려집니다.

- **`CancellationException`을 삼키지 않고 그대로 전파함**<br>취소를 삼키면 부모는 종료되었다고 판단하는데 자식 작업이 계속 실행됩니다. `runCatching`은 `CancellationException`까지 `Result.failure`로 바꾸므로 코루틴 경계에서 그대로 쓰지 않습니다.
- **취소만 빼고 잡는 범용 도우미에 의존하지 않음**<br>호출부 하나만 빠져도 취소가 삼켜지며, 그런 도우미가 자주 필요하다면 예외를 연산자 경계(`catch`, `retryWhen`)로 옮겨야 한다는 신호입니다.
- **협력적 `suspend` 호출 직후와 `catch` 블록마다 `ensureActive()`를 덧대지 않음**<br>하위 `suspend` 함수가 취소 계약을 지키면 취소 시 이미 `CancellationException`을 던져 중단합니다. 이미 위에서 `CancellationException`을 다시 던졌는데 아래의 도메인 예외나 일반 예외 `catch` 블록마다 `ensureActive()`를 또 호출하면, 예외 던지기로 제어 흐름을 끊어 상태 갱신만 건너뛰는 셈이 되고 하위 레이어가 취소를 삼키거나 다른 예외로 감싼 버그가 가려집니다.

```kotlin
// 피해야 하는 형태
viewModelScope.launch {
    try {
        val result = repository.submit(command)
        ensureActive()
        applyResult(result)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: ApiException) {
        ensureActive()
        mutableState.update { it.copy(error = error) }
    } catch (_: Exception) {
        ensureActive()
        mutableState.update { it.copy(error = UnknownError) }
    }
}
```

```kotlin
// 권장하는 형태: 하위 경계가 취소 계약을 지키고, 상위는 복구 가능한 실패만 처리함
viewModelScope.launch {
    try {
        val result = repository.submit(command)
        applyResult(result)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: ApiException) {
        mutableState.update { it.copy(error = error) }
    } catch (_: Exception) {
        mutableState.update { it.copy(error = UnknownError) }
    }
}
```

- **`ensureActive()`는 아래 세 가지 경계에만 제한적으로 씀**
  - **중단점 없는 CPU 연산 루프**<br>긴 계산 중간에 협력적 취소 지점을 만들 때 씁니다.
  - **외부 I/O나 블로킹 콜백 경계**<br>HTTP 엔진이나 파일 I/O가 취소로 소켓을 닫으며 `IOException` 같은 일반 예외를 던질 때, 해당 하위 경계의 `catch`에서 호출자 취소 여부를 확인해 `CancellationException`으로 계약을 복원합니다.
  - **다른 작업의 취소와 현재 스코프의 취소를 구분하는 경계**<br>교체된 하위 실행이 던진 `CancellationException`은 결과 없이 종료하되, 호출자 코루틴 자체가 취소된 경우에는 취소를 다시 전파해야 할 때 씁니다.
- **테스트 대역에서도 `suspendCoroutine`으로 비협력적 취소를 흉내 내지 않음**<br>취소에 반응하지 않는 `suspendCoroutine`으로 테스트를 쓰면 프로덕션 코드에 방어용 `ensureActive()`를 억지로 넣게 됩니다. `CompletableDeferred.await()`나 `suspendCancellableCoroutine`으로 협력적 취소 계약을 검증합니다.

---

## 4장. 핫과 콜드, 상태와 사건

로그인 상태나 연결 상태처럼 수집자가 없어도 유지되는 값은 핫 스트림으로 다룹니다. 내보내는 정보의 성격에 맞는 타입을 고르고, 콜드를 핫으로 바꾸는 지점을 하나로 제한합니다.

### 항목 11. 상태는 `StateFlow`, 사건은 채널이나 `SharedFlow`로 냅니다

`StateFlow`는 현재 상태를 보여 주는 데 최적화되어 있어 같은 값을 무시하고 빠르게 바뀐 중간값을 합칩니다. 버려지면 안 되는 사건을 `StateFlow`에 넣으면 이 동작이 그대로 버그가 됩니다.

| 내보내는 대상 | 타입 | 전달 성질 |
| --- | --- | --- |
| 현재 상태 | `StateFlow` | 같은 값 무시, 빠른 갱신 병합 |
| 일어난 사건 | `Channel`, `SharedFlow` | 각 항목 유지, 병합 없음 |

- **한 번만 전달해야 하는 사건은 `StateFlow`나 `replay = 1`인 `SharedFlow`에 담지 않음**<br>`StateFlow`에서는 같은 오류 토스트가 연속으로 올 때 두 번째가 무시되고, 처리 뒤 `null`로 되돌리는 코드가 필요합니다. `replay = 1`은 화면 회전처럼 다시 구독할 때 이전 화면 이동 사건을 다시 전달합니다.
- **테스트에서 중간값을 확인하려고 별도 쓰기 이력을 남기지 않음**<br>중간값이 모두 의미 있다면 상태가 아니라 사건 타입으로 내보내는 편이 맞습니다.

### 항목 12. 거르기는 받는 쪽에서 합니다

생산자가 현재 소비자 하나만 기준으로 중복 값을 미리 버리면, 같은 값이 다시 도착했다는 사실이 필요한 다른 소비자(로그, 통계, 재시도 판단)가 그 정보를 받을 수 없습니다.

- **공개 Flow는 사건을 그대로 내보내고 `distinctUntilChanged` 같은 가공은 소비자가 붙임**<br>생산자를 고치지 않고도 소비자마다 필요한 전달 방식을 선택할 수 있습니다.

### 항목 13. 콜드를 핫으로 바꾸는 지점은 하나로 정합니다

`stateIn`과 `shareIn`을 호출하는 순간 업스트림의 수명이 수집자에서 스코프로 바뀝니다.

- **`stateIn`과 `shareIn`은 상태를 소유한 경계(ViewModel, 공유 Repository)에서 한 번만 호출함**<br>함수 호출마다 `stateIn`을 새로 만들면 같은 업스트림이 중복 실행되고 스코프가 끝날 때까지 자원이 남습니다.
- **구독자가 없을 때 멈춰도 되는 흐름은 `SharingStarted.WhileSubscribed`를 씀**<br>앱 전역에서 백그라운드까지 유지해야 할 명확한 이유가 없는 한 `SharingStarted.Eagerly`를 습관적으로 쓰지 않습니다.

---

## 5장. 설계

개별 연산자를 올바르게 써도 전체 구조가 명령형이면 순서와 상태 버그가 남습니다. 선언과 실행을 나누고, 디스패처와 작은 연산자의 책임을 분리합니다.

### 항목 14. 선언과 실행을 나눕니다

호출부가 `init`, `configure`, `start`를 정해진 순서대로 불러야 하는 API는 순서를 어겼을 때 런타임에야 실패하고, 실행 중 재설정을 막기 위한 상태 검사가 늘어납니다.

- **설정은 빌더나 DSL로 받아 `build()`에서 불변 값으로 확정하고, 확정된 값으로 Flow를 만듦**<br>기본값과 검증이 `build()` 한곳에 모이고, 실행 중 설정이 바뀌지 않습니다.
- **모드 분기는 최상위에서 한 번만 나누고 하위 단계는 같은 연산자를 공유함**<br>단계마다 같은 조건 분기를 반복하면 모드가 추가될 때 일부 분기를 놓치기 쉽습니다.

### 항목 15. 디스패처는 경계에서 한 번 정합니다

함수마다 `withContext(Dispatchers.IO)`를 넣으면 호출 경로에 따라 스레드 전환이 겹치고, 하드코딩된 디스패처는 테스트의 가상 시간 스케줄러를 우회합니다.

- **공개 진입점에서 `flowOn`을 한 번 적용하고 내부에서는 디스패처를 바꾸지 않음**<br>디스패처가 필요하면 하드코딩하지 않고 생성자나 매개변수로 주입받아 `runTest` 가상 시간에서 검증할 수 있게 합니다.

### 항목 16. 연산자는 작게 만들고 따로 테스트합니다

표준 연산자로 표현되지 않는 반복 흐름을 수십 줄짜리 `suspend` 함수에 `launch`, `Deferred`, `finally`와 함께 섞으면 수정 범위와 테스트 원인을 좁히기 어렵습니다.

- **반복되는 흐름 패턴은 10줄 안팎의 확장 함수로 분리해 `runTest`로 계약만 따로 검증함**<br>연산자 하나가 계약 하나를 지키도록 고정하면, 상위 흐름은 어떤 연산자를 어떤 순서로 이었는지만 보고 읽을 수 있습니다.

```kotlin
fun <T> Flow<T>.firstChunk(size: Int): Flow<List<T>> {
    return flow {
        val kept = ArrayList<T>(size)
        collect { value ->
            kept += value
            if (kept.size == size) emit(kept.toList())
        }
    }.take(1)
}
```

---

## 요약

| 장 | 핵심 원칙 |
| --- | --- |
| 수명 | 상위 조립 경계가 `run()`과 콜드 Flow의 수명을 정하고 `CoroutineScope` 주입과 `Job` 수동 관리를 피함 |
| 상태와 끝나는 조건 | 종료 연산자가 끝을, `fold`와 `scan`이 누적 상태를, `collectLatest`와 단일 실행 합류가 동시성 의도를 맡음 |
| 예외와 취소 | 예외는 경계에서 상태로 바꾸고 취소는 전파하며 `ensureActive`는 경계에만 씀 |
| 핫과 콜드 | 상태와 사건을 타입으로 나누고 핫 전환은 소유 경계에서 한 번만 함 |
| 설계 | 선언과 실행을 나누고 디스패처는 경계에서 한 번 정하며 연산자는 작게 분리함 |
