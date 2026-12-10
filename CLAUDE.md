# CLAUDE.md

AI 코딩 도구에게 준 프로젝트 지침이다. 작업 시작 전에 이 파일을 읽게 했다.

## 프로젝트
- 서비스: sugang-live (수강신청 정각 몰림 연습). 앱은 과제 전에 만든 기존 프로젝트이고 `app/`에 있다. 이번 과제의 대상은 인프라다.
- 환경: Solid Cloud(CloudStack, 존 DKU). 접속은 OpenVPN. 공인 IP는 쓰지 않는다.
- 구성: Terraform으로 CKS(K8s 1.32.5), MySQL VM, Nginx LB VM, k6 부하 생성기 VM. K8s 리소스는 `k8s/app.yaml`.
- 우선순위: 성능과 확장 1순위, 가용성 2순위.

## 지켜야 할 규칙
1. 비밀 값은 대화, 코드, 로그, 캡처, 커밋에 쓰지 않는다. API 키와 DB 비밀번호는 macOS Keychain에서 `TF_VAR_api_key`, `TF_VAR_secret_key`, `TF_VAR_db_password` 환경변수로만 전달한다.
2. `terraform apply`, `destroy`, `-replace`는 기본적으로 사용자가 자기 터미널에서 실행한다. AI는 `fmt`, `validate`, `plan` 결과까지 준비한다. 사용자가 명시적으로 맡긴 경우에만 AI가 실행하고, 그때도 `plan` 요약(추가, 변경, 삭제 수)을 먼저 확인하고 키 값을 출력하지 않는다.
3. 모든 Terraform 변경은 `terraform fmt -check`와 `validate`를 통과한 뒤 사람이 `plan`을 읽고 적용한다. `plan`에서 의도하지 않은 교체가 보이면 중단한다.
4. `git push`는 사용자가 실행한다. 다음 파일은 저장소와 제출물에 넣지 않는다: `*.tfstate`, `*.tfvars`(예시 제외), `*.tfplan`, kubeconfig, `.env`, `*.ovpn`, `*.pem`.
5. 숫자 주장은 `evidence/`의 원본 파일이 있어야 쓴다. 근거가 없으면 "미측정"이라고 적는다.
6. 시험이 성공으로 나오면 장애가 실제로 걸렸는지 먼저 확인한다(노드 상태, LB 오류 로그). 효과를 입증하지 못한 개선은 "입증 못 함"으로 적는다.
7. 부하 시험은 이 과제용으로 배포한 사본에만 건다. 운영 중인 외부 서비스에는 걸지 않는다.
8. 사용자의 기존 VM(`kangdaeun-32220018`)은 건드리지 않는다.

## 작업 순서
- 설계 문서(`docs/`)와 시나리오(`scenarios/`)는 증거 파일을 만든 뒤에 쓴다.
- 보고서는 `python3 docs/build_report.py`로 `docs/REPORT.md`와 PDF를 만든다. 제출 압축은 `bash scripts/package.sh`.
- 제출 전에 gitleaks로 압축 해제본을 검사한다.

## 이 지침으로 막은 일
`ai-log.md`의 AI 실수 기록에 사례가 있다. 예: 키 입력 프롬프트에서 `apply`가 대기한 일(8번), 장애가 걸리지 않은 시험을 성공으로 본 일(14번), 복구 결과를 행 수로 대조해 불완전 복구를 찾은 일(15번).
