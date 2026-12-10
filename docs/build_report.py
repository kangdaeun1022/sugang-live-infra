#!/usr/bin/env python3
"""Assemble docs/REPORT.md from the section files and render docs/REPORT.pdf.

Mermaid blocks are rendered by mermaid.js (pinned CDN version) inside headless Chrome; the Markdown goes
through pandoc to HTML and headless Chrome prints the PDF. Run from anywhere: python3 docs/build_report.py
Use --no-pdf to only rebuild REPORT.md.
"""
import re
import subprocess
import sys
import tempfile
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
DOCS = ROOT / "docs"
CHROME = "/Applications/Google Chrome.app/Contents/MacOS/Google Chrome"

TITLE = """# 인프라 설계 및 구축 최종 과제 보고서

**서비스**: sugang-live (수강신청 정각 몰림 연습) on Solid Cloud
**학번 / 학과**: 32220018 / 컴퓨터공학과
**우선순위**: 성능·확장 1위, 가용성 2위
**저장소**: README.md 참조

---

## 0. 요약
- **무엇을 만들었나**: Terraform으로 Kubernetes 클러스터(4노드), Nginx 로드밸런서 VM, MySQL VM, 부하 생성기 VM을 만들고 앱을 배포하는 구성.
- **핵심 측정**:
  - 500명 정각 몰림: LB 연결 한도(768)가 병목이었고 조치 후 실패 6.32% → 0.00%, 전체 p95 1.94 s, 오픈 1초 구간 1,509 req/s.
  - 장애(S1): 파드 1개 구성에서 파드 삭제 시 31초간 실패 16.34% → 파드 3개 이상 + PDB로 0.00%. 노드 불통은 27,001건 중 1건.
  - 복구: 바이너리 로그 시점 복구가 사고 시각의 행 수와 일치(951/3,295), RTO 1.5 초(데이터 71 KB 기준).
  - 정적 분석: Trivy K8s 14건 → 2건, Gitleaks 0건, TFLint 0건.
- **정직하게 적는 한계**: 신청 쓰기가 좌석 한 행에 직렬화돼 500명에서 신청 p95가 시험마다 2.9~10.5 s로 흔들렸고, 앱 변경 없이는 풀지 못했다. 컨트롤 플레인, DB, LB는 단일 장애점이다.
- **앱의 출처**: sugang-live는 과제 이전에 만든 기존 프로젝트다. 평가 대상은 인프라 설계, 구축, 측정, 시나리오 대응이다.

"""

LIMITS = """# 9. 한계와 향후 과제
| 항목 | 상태 | 다음 단계 |
|---|---|---|
| 좌석 한 행 `UPDATE` 직렬화 | 미해결, 신청 p95 불안정 | 좌석 카운터를 Redis 등으로 분리하거나 접수 큐로 일괄 반영 (앱 변경 필요) |
| 컨트롤 플레인, DB, LB 단일 구성 | 수용 위험 | DB 복제본, LB 이중화 (비용과 고정 IP 공유 방식 필요) |
| 백업이 DB VM 디스크에만 있음 | 미구현 | 덤프를 다른 VM이나 오브젝트 스토리지로 주기 복사, 큰 데이터로 RTO 재측정 |
| 모니터링 | Prometheus/Grafana 미설치, 시험별 CPU 샘플로 대체 | LB 연결 수와 5xx 경보 추가 |
| 부하 생성기 1 vCPU | 500 VU가 측정 상한 | 부하 생성기 증설로 1,000 VU 이상 측정 |
| 반복성 | 500 VU 지연이 시험마다 흔들림 | 같은 조건으로 5회 이상 반복해 분산 보고 |
| 워커 IP 수동 입력 | 공급자 제약 | CloudStack API로 조회하는 스크립트 |
"""


def mermaid_to_html(md: str) -> str:
    """Turn ```mermaid blocks into <pre class="mermaid"> so mermaid.js renders them in headless Chrome."""
    return re.sub(r"```mermaid\n(.*?)```", lambda m: '<pre class="mermaid">\n' + m.group(1) + "</pre>", md, flags=re.S)


MERMAID_HEAD = (
    '<script type="module">import mermaid from "https://cdn.jsdelivr.net/npm/mermaid@11.4.1/dist/mermaid.esm.min.mjs";'
    'mermaid.initialize({startOnLoad:false,theme:"default",fontFamily:"Apple SD Gothic Neo, sans-serif"});for(const n of document.querySelectorAll("pre.mermaid")){try{await mermaid.run({nodes:[n]});}catch(e){n.textContent="diagram error: "+e;}}</script>'
)


def main() -> None:
    parts = [TITLE]
    for name in ["requirements", "design", "build", "operations", "security"]:
        parts.append((DOCS / f"{name}.md").read_text())
    ai = (ROOT / "ai-log.md").read_text()
    parts.append("# 6. AI 활용\n" + re.sub(r"^# .*\n", "", ai, count=1, flags=re.M))
    parts.append((DOCS / "business.md").read_text())
    s1 = (ROOT / "scenarios" / "S1-failure.md").read_text().replace("# S1.", "## S1.", 1)
    s2 = (ROOT / "scenarios" / "S2-growth.md").read_text().replace("# S2.", "## S2.", 1)
    parts.append("# 8. 시나리오 대응\n\n" + s1 + "\n\n" + s2)
    parts.append(LIMITS)
    report = "\n\n".join(parts)
    rebuild = DOCS / "rebuild_result.txt"
    report = report.replace("REBUILD_RESULT", rebuild.read_text().strip() if rebuild.exists() else "아직 실측하지 않았다. 부분 재생성은 위 표에 실측했다(VM 1대 22 s, LB 교체 22 s, 클러스터 포함 전체 apply 4 m 53 s). destroy부터 서비스 응답까지의 전 구간 시간은 미측정이다.")
    (DOCS / "REPORT.md").write_text(report)
    print("REPORT.md:", len(report), "chars")
    if "--no-pdf" in sys.argv:
        return
    with tempfile.TemporaryDirectory() as td:
        out = Path(td)
        (out / "r.md").write_text(mermaid_to_html(report).replace("](../evidence/", f"]({ROOT}/evidence/"))
        (out / "head.html").write_text(MERMAID_HEAD)
        (out / "r.css").write_text(
            "body{font-family:-apple-system,'Apple SD Gothic Neo',sans-serif;font-size:11pt;line-height:1.5;"
            "max-width:900px;margin:0 auto;padding:0 12px}"
            "table{border-collapse:collapse;font-size:9.5pt;margin:8px 0}"
            "th,td{border:1px solid #bbb;padding:3px 7px;vertical-align:top}th{background:#f0f0f0}"
            "code{background:#f4f4f4;padding:0 3px;font-size:9.5pt}pre{background:#f4f4f4;padding:8px;overflow-x:auto}"
            "img{max-width:100%}h1{border-bottom:2px solid #333;padding-bottom:4px;page-break-before:always}"
            "h1:first-of-type{page-break-before:avoid}")
        subprocess.run(["pandoc", str(out / "r.md"), "-f", "gfm", "-t", "html5", "-s",
                        "--metadata", "title=최종 과제 보고서", "-c", "r.css", "-H", str(out / "head.html"),
                        "--resource-path", str(out), "-o", str(out / "r.html")], check=True)
        subprocess.run([CHROME, "--headless=new", "--disable-gpu", "--no-pdf-header-footer", "--virtual-time-budget=30000",
                        f"--print-to-pdf={DOCS / 'REPORT.pdf'}", f"file://{out / 'r.html'}"],
                       check=True, capture_output=True)
        print("REPORT.pdf written")


if __name__ == "__main__":
    main()
