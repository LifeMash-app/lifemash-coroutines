# LifeMash Coroutines

## 공통 문서 작성 기준

- **작업 상태와 검증 결과는 노션 개발 진행상황에 기록함**<br>[개발 진행상황](https://app.notion.com/p/40d3109f417e80ca815ccfe4a8b66487)의 `LM-` 작업에 씁니다
- **별도 worktree에서는 이 파일의 문서 링크를 원본 저장소 위치 기준으로 해석함**

## 라이브러리 작업 기준

- **Android와 제품 모델 의존성을 더하지 않음**<br>이 저장소는 Kotlin Multiplatform(JVM, iOS) 코루틴 공통 라이브러리입니다
- **공개 API는 동작과 취소, 버퍼 경계를 문서화하고 그 동작을 코루틴 테스트로 검증함**
- **코루틴과 Flow 설계 기준은 [이펙티브 코루틴 플로우](docs/effective-coroutines-flow.md)를 따름**<br>수명과 취소는 스코프와 연산자 구조로 표현하고, `ensureActive()`는 중단점 없는 루프, 외부 I/O 경계의 취소 복원, 외부 취소 구분에만 제한적으로 씁니다
- **주석과 문서화 주석은 한국어 합니다체로 씀**
- **JDK 21에서 `./gradlew check assemble`을 실행함**<br>소스는 commonMain에 두고 JVM 전용 API를 쓰지 않으며, 바이트코드 대상은 JVM 17입니다
- **Kotlin이나 kotlinx.coroutines 버전을 바꾸면 소비 프로젝트 호환성을 검증함**
- **새 API는 여러 프로젝트에서 실제로 쓰는 근거가 있을 때 더함**<br>기본 연산자를 무조건 대체하지 않습니다
- **자격을 소스, 문서, 로그에 기록하지 않음**
- **이미 게시한 패키지 버전을 덮어쓰지 않음**
- **커밋과 PR에는 바뀐 동작, 이유, 검증만 씀**<br>내부 작업 번호, 환경과 세션 정보, `Co-Authored-By`는 넣지 않습니다

<!-- conventions:start -->
<!-- planning/tools/conventions/sync_agents.py가 planning/docs/conventions/rules에서 만듭니다. 이 구간을 직접 고치지 않습니다. -->
## 개발 컨벤션

- 저장소 문서, PR 본문, 이슈, 노션, 커밋 설명을 쓸 때 [PAWG `pawg-mode`](../lifemash-pawg/skills/pawg-mode/SKILL.md)를 따릅니다.
- 규칙의 원본, 근거, 절차는 [LifeMash 개발 컨벤션](../planning/docs/conventions/README.md)에 있고, 리뷰에서는 규칙을 ID로 가리킵니다.

### [이름 규칙](../planning/docs/conventions/rules/naming.md)

- **N-01** 함수와 변수는 lowerCamelCase, 타입은 UpperCamelCase, 상수는 UPPER_SNAKE_CASE로 씁니다. (검사: detekt, 리뷰)
- **N-02** 도메인 개념은 [코드 용어 사전](../planning/docs/conventions/rules/terms.md)에 등록한 단어로 씁니다.
- **N-03** 사전에 없는 개념은 사전에 먼저 등록한 뒤 코드에 씁니다.
- **N-04** 타입 이름은 분류 단어를 앞에 둡니다.
- **N-05** 한 폴더의 타입은 같은 분류 단어 하나로 시작합니다.
- **N-06** 패키지나 폴더 이름에 있는 단어는 타입 이름에서 뺍니다.
- **N-07** 하는 일을 말하지 않는 이름(`Utils`, `Manager` 등)을 쓰지 않습니다.
- **N-08** 함수 이름은 하는 일을 말하는 동사구로 씁니다.
- **N-09** 같은 모듈에 이름이 같고 하는 일이 다른 함수를 두지 않습니다.
- **N-10** 같은 일은 Kotlin, Swift, TypeScript에서 같은 동사로 씁니다.
- **N-11** 변수와 매개변수 이름은 타입이 가리키는 대상과 그 소유자를 말합니다.
- **N-12** 시각과 버전은 `updatedAt`, `revision`처럼 이름으로 구분합니다.

### [테스트 작성](../planning/docs/conventions/rules/testing.md)

- **T-01** 구현을 그대로 복제하지 않고 바뀌면 안 되는 결과를 검증합니다.
- **T-02** 테스트 이름은 검증하는 동작을 한글 문장으로 씁니다.
- **T-03** 이름이 영어인 기존 테스트는 그 테스트를 고칠 때 한글 문장으로 바꿉니다.
- **T-04** 본문은 준비, 실행, 검증 단계로 나누고 단계마다 한 줄 주석을 둡니다.
- **T-05** 중간 값에 이름을 붙이고 단언문 안에서 계산하지 않습니다.

### [결정 기록](../planning/docs/conventions/rules/decision-records.md)

- **D-01** 아키텍처 규칙, 공개 계약, 모듈 구성을 바꾸는 PR은 결정 파일을 더하거나 고칩니다.
- **D-02** 저장소의 결정 기록에는 구현 결정만 둡니다.
- **D-03** 결정 파일 이름은 `ADR-<네 자리 순번>-<영문 대문자 이름>.md`입니다.
- **D-04** 본문은 결정, 근거, 기각한 대안, 남은 위험 순서로 씁니다.
- **D-05** 결정이 바뀌거나 없어져도 파일을 지우지 않습니다.
- **D-06** 다른 사람의 환경에서 의미가 없는 값과 진행 상황은 적지 않습니다.

### [문서 문체](../planning/docs/conventions/rules/writing.md)

- **W-01** 비유, 의인화, 질문형 제목 대신 실제 동작과 값을 씁니다.
- **W-02** 한 생각은 연결 어미로 이어 한 문장에 쓰고, 생각이 바뀌는 곳에서 문장을 나눕니다.
- **W-03** 결론을 첫 문장에 쓰고 한 사실은 한 곳에만 씁니다.
- **W-04** 엠대시와 가운뎃점을 쓰지 않습니다.
- **W-05** 표 칸에는 단어, 숫자, 짧은 구만 넣습니다.
- **W-06** 목록 항목은 결정을 말하는 굵은 이름 뒤 다음 줄에 설명을 씁니다.
- **W-07** 저장소 문서와 이슈에는 형광펜을 쓰지 않습니다.
- **W-08** 한 낱말은 한 개념에만 쓰고, 널리 쓰는 외래어와 코드 이름은 그대로 씁니다.

### [포맷과 정적 검사](../planning/docs/conventions/rules/static-analysis.md)

- **S-01** 포맷은 EditorConfig와 formatter가 정하고 리뷰에서 다투지 않습니다. (검사: ktlint, SwiftLint)
- **S-02** 검사 설정에서 기본값과 다르게 둔 규칙에는 이유를 한 줄 주석으로 남깁니다.

### [버전과 변경 기록](../planning/docs/conventions/rules/versioning.md)

- **V-01** 버전은 시맨틱 버전입니다.
- **V-02** 게시한 버전과 `v<버전>` 태그는 옮기거나 덮어쓰지 않습니다.
- **V-03** `CHANGELOG.md`는 Keep a Changelog 1.1.0 형식으로 씁니다.
- **V-04** 호환이 깨지는 항목은 `(호환 깨짐)`으로 시작해 분류의 맨 위에 둡니다.
- **V-05** 호환이 깨지는 버전 절 끝에는 바꾸기 전과 후의 코드를 둡니다.
- **V-06** 공개 API를 바꾸는 PR은 같은 PR에서 `[Unreleased]`에 항목을 더합니다.
<!-- conventions:end -->
