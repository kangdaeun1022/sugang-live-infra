# AI 활용 기록 (Claude Code, 이 프로젝트)

## AI에게 준 작업 규칙
- 저장소 루트의 `CLAUDE.md`에 적어 두었고 도구가 세션을 시작할 때마다 이 파일을 읽는다.
- 스펙을 먼저 준다: 과제 안내서(채점 기준), W9~W14 실습 PDF, 기존 sugang-live 문서.
- 모든 Terraform 변경은 `terraform fmt`, `validate`를 통과하고, 사람이 읽은 `plan`을 거친 뒤에 `apply`한다.
- apply, destroy, -replace는 기본적으로 내가 내 터미널에서 실행한다. 비밀 값은 환경변수와 macOS Keychain으로만 넘기고 AI 대화에 붙여 넣지 않는다. 예외로 캐시 시험과 LB 교체는 AI에게 실행을 맡겼다. 이때도 AI가 `plan` 요약(추가, 변경, 삭제 수)을 먼저 읽어 LB 자원만 바뀌는지 확인한 뒤 적용하게 했고, 키는 Keychain에서 읽되 값은 출력하지 않게 했다. 결과는 커밋과 증거 파일로 다시 확인했다.

## AI가 한 일
Terraform(클러스터, DB VM, LB VM), cloud-init 템플릿, Kubernetes 매니페스트, 보조 스크립트의 초안을 쓰고 수업 PDF를 읽어 그 패턴에 맞췄다.

## AI가 틀린 곳과 내가 잡은 방법
1. 첫 스모크 시험에서 격리 네트워크와 포트 포워딩을 썼다. W9 실습은 VPN을 거치는 Shared Network를 쓴다. apply 전에 W9 PDF를 읽다가 발견했고 코드를 다시 썼다.
2. "파일에넣어둠"을 "키가 파일에 있다"로 이해했다. 내 뜻은 W9~W14 강의 PDF였다. AI가 키 파일을 찾지 못했을 때 드러났고 내가 바로잡았다.
3. 코드에는 DB `root_disk_size = 30`이었지만 플랫폼은 20으로 보고했다. 교체가 필요 없는 VM에 `plan`이 "forces replacement"를 보였다. 코드를 20으로 고쳤다.
4. MySQL 설정 덮어쓰기 파일을 `99-sgl.cnf`로 만들었다. 이 파일이 `mysqld.cnf`보다 먼저 읽혀서 bind-address가 127.0.0.1로 남았고, 파드는 "Connection refused"를 받았다. 파드 로그와 `ss -ltn`으로 찾았고 `zz-sgl.cnf`로 이름을 바꿨다.
5. user_data를 제자리에서 바꾸면 cloud-init이 다시 돈다고 가정했다. 다시 돌지 않는다. Nginx LB는 VM을 교체할 때까지 잘못된 설정을 유지했다.
6. 정리에 실패한 뒤 컨트롤 노드 `/tmp`에 누구나 읽을 수 있는 Kubernetes 관리자 설정 사본을 남겼다. `rm` 오류를 보고 알아챘고 바로 지웠다.
7. ssh와 curl이 타임아웃 났을 때 처음에는 LB를 의심했다. 실제 원인은 내 VPN이 끊긴 것이었다. `ping` 손실이 100%였다.
8. `TF_VAR_*` 환경변수가 없는 탭에서 `terraform apply ... | tail`을 실행하라고 안내했다. Terraform은 보이지 않는 `var.api_key` 입력 프롬프트에서 9분 넘게 기다렸다. `ps`(S+ 상태의 프로세스)와 콘솔에서 LB VM이 그대로인 것을 보고 찾았다. 해결: 같은 명령 안에서 Keychain에서 키를 불러오고, 변수가 없으면 바로 실패하도록 `-input=false`를 쓴다.
9. 500 VU 실패의 원인을 DB나 1 vCPU 부하 생성기로 추측했다. 먼저 DB와 부하 생성기 CPU 수집을 넣었더니 둘 다 낮았다(DB 29%, 부하 생성기 14%). 실제 원인은 Nginx `worker_connections 768`과 열린 파일 한도 1024였고, k6 `EOF` 오류와 LB 로그에서 찾았다.
10. LB 한도를 고친 뒤 500 VU 문제가 해결됐다고 선언했다. 다음 실행이 다시 실패했다(502 `no live upstreams`). `max_fails=2`와 연결 타임아웃 1초 때문에 연결이 몰리는 순간 모든 노드가 한꺼번에 빠졌다. 직전의 성공 결과를 믿지 않고 LB 오류 로그를 읽어서 잡았다.
11. Hikari 풀 30, 미리 띄운 파드 6개, 동시 신청 상한을 대조 실행 없이 "개선"으로 넣었다. 반복 실행에서 신청 p95가 2.9초에서 10초까지 흔들려서 어느 것도 입증되지 않았다. 입증 못 함으로 기록했고(evidence/05) 동시 신청 상한은 되돌렸다.
12. Linux 습관대로 macOS에서 `sed -i`를 실행했다. 명령이 실패해 `&&`로 이어진 배포가 건너뛰어졌고, "동시성 8" 시험이 이전 값 0으로 돌았다. 측정 전에 파드 안의 환경변수를 출력해서 잡았다.
13. VM 네트워크 10.0.0.0/16에서 8080 포트로만 들어오게 하는 NetworkPolicy를 넣고, `/battle`이 200을 반환하자 보안 조치를 끝냈다고 했다. 300 rps에서 요청의 24%가 실패했다. kube-proxy가 노드 사이에서 전달할 때 파드/터널 출발지 주소(192.168.0.0/16)를 쓰는데 정책이 이를 막았다. 150 rps 실행보다 실패율이 급증한 것과 LB 로그(`upstream timed out`)로 잡았다. 해결: 192.168.0.0/16도 허용했고, 재실행에서 300 rps와 600 rps 모두 실패 0건이었다. 교훈: curl 한 번은 네트워크 규칙의 시험이 아니다.
14. 첫 노드 장애 시험을 `systemctl stop containerd kubelet`으로 만들었고 오류 0건이 나왔다. containerd가 멈춰도 컨테이너는 계속 돌기 때문에 아무것도 실패하지 않았다. 다음에는 iptables INPUT 규칙으로 NodePort 트래픽을 막았지만 이것도 효과가 없었다. kube-proxy가 INPUT보다 앞선 PREROUTING에서 DNAT하기 때문이다. `raw/PREROUTING`에서 막았을 때만 실제 장애가 걸렸다. 두 무효 실행은 evidence/s1/invalid-*에 남겨 두었다.
15. 첫 시점 복구(PITR) 실행은 덤프를 복원했지만 binlog 이벤트를 하나도 재생하지 않았는데도 "성공"처럼 보였다. `mysqlbinlog --database`는 `--rewrite-db` 뒤에 적용돼서 필터가 모든 이벤트를 버렸고, 시험 자체가 자기 binlog를 오염시켰다. 복원된 행 수를 사고 시점에 기록한 행 수와 비교해서 잡았다.

16. nginx가 디렉터리를 만들어 준다고 가정하고 `proxy_cache_path /var/cache/nginx/sgl`을 넣었다. Ubuntu 패키지에는 `/var/cache/nginx`가 없고 nginx는 경로의 마지막 단계만 만들어서 첫 LB 교체 뒤 nginx가 뜨지 않았다(`curl`이 000 반환). 렌더링한 설정의 `nginx -t`는 Docker에서 통과했는데, 그 이미지에는 디렉터리가 있었기 때문이다. curl 결과와 LB의 `journalctl -u nginx`(`mkdir() failed (2: No such file or directory)`)로 잡았다. 해결: 템플릿에 `mkdir -p /var/cache/nginx`를 넣고, 실행 중인 서버를 손으로 고치지 않고 LB를 다시 교체했다(33초).

17. 두 번째 LB의 keepalived 상태 검사를 `/usr/bin/pidof nginx`로 썼다. 두 LB VM 모두 nginx와 keepalived는 떴지만 어느 쪽도 가상 IP를 갖지 못했다. `journalctl -u keepalived`에 `killall5: usage`가 반복됐는데, `pidof`가 `killall5`의 링크라서 keepalived 안에서 실패했고 두 노드가 모두 장애 상태에 머물렀다. `apply complete`를 믿지 않고 어느 VM이 가상 IP를 가졌는지 확인해서 잡았다. 해결: 검사를 `systemctl is-active --quiet nginx`로 바꾸고 두 LB VM을 다시 교체했다(43초).

18. 외부 복구 시험에서 AI가 RPO를 "복사본의 마지막 커밋부터 장애까지"로 계산해 80초를 출력했다. 이 구간에는 장애 전의 쉬는 시간이 들어 있어서 유실 구간이 아니다. 동기화가 최신이었는데도 두 시험에서 같은 신청 18건이 유실된 것을 보고 의심했다. 원본 DB를 조회해 보니 그 행들은 마지막 동기화가 시작된 뒤, 장애 약 5초 전에 쓰였다(`evidence/backup/2026-12-10-offsite-restore-analysis.txt`). 해결: RPO를 장애 시각에서 마지막 성공 동기화의 시작 시각을 뺀 값으로 바꾸고, 1회 관측값으로 보고한다.

19. 첫 LB 장애 전환 시험은 첫 실패와 마지막 실패만 출력해서 36.8초의 실패 구간처럼 보였다. 100 ms 간격의 실패 22건으로는 36.8초를 채울 수 없어서 의심했다. 출력에 실제 전환과 무관한 단발 타임아웃이 섞여 있었다. 해결: 스크립트가 실패를 구간별로 묶도록 고치고 시험을 다시 했다(전환 구간 3.5초, 2.3초).

20. 두 번째 LB를 추가한 뒤 AI는 시험 스크립트의 기본 주소만 가상 IP로 바꿨다. 스크립트는 같은 주소로 SSH 접속해 nginx 로그도 읽기 때문에, 가상 IP를 가진 VM의 로그만 읽고 다른 LB의 로그는 놓치게 된다. 내가 검토하다 발견해서 직접 고쳤다. `scripts/lb-addresses.sh`가 HTTP는 가상 IP로 보내고 로그는 두 LB의 물리 주소에서 모두 모은다(커밋 `ab198d2`).

21. 복구 시험에서 동기화가 0건인 경우를 처리하면서 AI는 RPO를 `nan`으로 출력하게 했다. 이 검사는 MySQL을 이미 멈춘 뒤에 돌아서, 문제를 알기 전에 장애가 먼저 일어난다. 내가 검토하다 발견해서 검사를 장애 전으로 옮겼다. 이제 외부 동기화가 한 번도 성공하지 않으면 스크립트는 MySQL을 멈추지 않고 중단한다(커밋 `2805c0c`).

22. LB 2대를 방화벽 규칙과 함께 다시 만든 뒤 장애 전환 시험이 "장애 중 가상 IP 주인: none"을 출력했다. 실패 구간은 2.2초로 끝났는데 주인이 없다는 결과는 앞뒤가 맞지 않았다. 백업 LB의 `journalctl -u keepalived`에는 같은 시각에 `Entering MASTER STATE`가 있었다. 원인은 AI가 쓴 시험 스크립트의 ssh 옵션이었다. 교체된 VM은 호스트 키가 새로 바뀌는데, 스크립트가 새 키를 받지 않아 주인 확인 ssh가 조용히 실패했다. 해결: ssh에 `StrictHostKeyChecking=accept-new`를 넣고, 잘못 측정된 결과 파일은 지운 뒤 다시 시험했다(2.6초, 장애 중 주인은 백업 LB).

23. binlog 실시간 전송용 복제 계정을 `'sgl_repl'@'<부하 생성기 주소>'`로 만들고, 정리 단계에서는 `DROP USER IF EXISTS sgl_repl`로 지우게 했다. 주소를 빼면 `'sgl_repl'@'%'`만 가리켜서 실제 계정은 남는다. 첫 시험 뒤 `mysql.user`를 조회해 계정이 남은 것을 보고 잡았다. 해결: 정리 단계에서 주소까지 넣어 지우고, 시험이 끝날 때마다 계정 수가 0인지 확인했다. 같은 시험에서 복구 VM이 예전 LB 주소를 다시 받아 옛 호스트 키 때문에 SSH가 막힌 일도 있었다. 이것도 스크립트가 복구 VM을 만든 직후 옛 키를 지우게 고쳤다.

## AI 결과를 확인한 방법
fmt와 validate, `plan`을 한 줄씩 읽기, `kubectl get nodes`, 파드 로그, DB의 `ss -ltn`, LB를 거친 curl, 이미지를 올리기 전 jar의 비밀 값 검사.

Codex로 같은 스택에서 S2를 50 VU와 500 VU로 다시 실행하고, 완료된 반복 수, HTTP 요청 수, 신청 결과, p95를 저장된 k6 JSON과 대조했다. 스크립트의 PITR 타이머 경계도 확인했고 PDF를 렌더링했으며 actionlint와 보안 검사를 로컬에서 돌렸다.

마지막 S2 실행에서는 Codex로 라운드 준비와 측정 실행을 분리한 뒤, k6 원본 요청 수와 MySQL 좌석 합계를 확인했다. VM 비용 모델을 AWS 공식 가격표와 청구 페이지와 비교했고 합성 백업으로 격리된 환경에서 복구해 복구된 웹 페이지가 응답할 때까지의 시간을 쟀다.
