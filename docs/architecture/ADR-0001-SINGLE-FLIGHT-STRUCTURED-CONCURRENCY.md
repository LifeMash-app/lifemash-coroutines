# SingleFlight는 숨은 스코프 대신 리더 코루틴에서 직접 실행하고 취소 시 대기자가 승계합니다

**결정** `KeyedSingleFlight`와 `SingleFlight`는 내부 `CoroutineScope`나 `SupervisorJob`을 만들지 않고 최초 진입 호출자(리더)의 코루틴에서 블록을 실행합니다. 리더가 취소되면 리더의 `finally` 정리가 끝난 뒤 남은 대기자가 새 리더로 이어받으며, 리더가 살아 있는 상태에서 블록 내부가 `TimeoutCancellationException`이나 일반 예외로 실패하면 슬롯을 비우고 모든 대기자에게 예외를 전파합니다.

**근거** 다섯 가지 구현 방식을 프로토타입으로 비교한 결과, 외부 스코프나 `run()` 없이 고아 코루틴과 `NonCancellable`과 정리 중첩을 모두 없애고 리더 디스패처 종료 상황까지 통과한 설계는 리더 실행 및 대기자 승계 방식뿐이었습니다.

| 방식 | 동시 합류 | 리더 취소 후 실행 | 반환 전 정리 완료 | 재진입 중첩 | `NonCancellable` | 고아 스코프 | 리더 디스패처 종료 | 외부 스코프 |
| --- | --- | --- | --- | --- | --- | --- | --- | --- |
| `0.3.0` (`SupervisorJob` + `cancel`) | 1 | 1 | `false` | `true` | `false` | `true` | 실패 | 불필요 |
| 리더 실행 및 대기자 승계 (`0.4.0`) | 1 | 2 | `true` | `false` | `false` | `false` | 통과 | 불필요 |
| `run()` + 키별 직렬 정리 | 1 | 1 | `false` | `false` | `false` | `false` | 통과 | 필요 |
| `Flow.shareIn(WhileSubscribed(0))` | 1 | 1 | `false` | `false` | `false` | `false` | 통과 | 필요 |
| 참조 카운트 + `NonCancellable cancelAndJoin` | 1 | 1 | `true` | `false` | `true` | `true` | 실패 | 불필요 |

실제 소비처인 모바일 세션 폐기 드레인(`MobileSessionRepository.flushPendingRevoke`)은 스코프를 소유하지 않는 순수 `suspend` 저장소이므로 외부 스코프 없는 구조가 필수입니다.

**기각한 대안**

- **참조 카운트와 `NonCancellable` `cancelAndJoin`**
  부모 스코프 밖에 놓인 `SupervisorJob`을 정리하려고 `NonCancellable`을 쓰는 형태라 [이펙티브 코루틴 플로우](../effective-coroutines-flow.md) 항목 1과 항목 4에 어긋나며, 리더의 전용 디스패처가 닫힐 때 합류한 대기자가 실패합니다.
- **`Flow.shareIn(WhileSubscribed(0))`**
  소유 스코프가 별도로 필요하고, 예외를 `Result`로 감싸야 하며, 마지막 구독자가 끊길 때 정리 완료를 기다리지 않습니다.
- **명시적 `suspend fun run()` 기반 공유 로더**
  고아 스코프와 `NonCancellable` 없이 리더 취소 시에도 단일 실행을 유지할 수 있는 건전한 구조이지만, 현재 회전형 토큰 갱신처럼 리더 취소와 무관한 장기 실행은 별도 세션 소유자가 담당하고 있어 두 번째 실사용처가 생길 때까지 추가를 보류합니다.

**남은 위험**

- 리더가 중간에 취소되고 대기자가 남아 있으면 대기자 쪽에서 블록이 한 번 더 실행됩니다. 멱등하지 않거나 중복 호출이 금지된 단일 네트워크 명령은 이 API 대신 수명 소유 경계가 있는 실행기를 사용해야 합니다.
