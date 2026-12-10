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

sugang-live(수강신청 정각 몰림 연습 서비스)를 Solid Cloud에 올린 기록이다. 학번 32220018, 컴퓨터공학과. 소스와 증거는 README.md에 적은 저장소에 있다.

---

## 0. 요약

수강신청 연습 사이트는 정각 한 시점에 접속이 몰리는 서비스라 성능과 확장을 1순위, 가용성을 2순위로 놓았다. Terraform으로 Kubernetes 클러스터(4노드), Nginx 로드밸런서 VM, MySQL VM, 부하 생성기 VM을 만들고 앱을 배포했다. 앱은 과제 전에 만든 기존 프로젝트이고 이번 과제에서 새로 한 일은 인프라 설계, 구축, 측정, 시나리오 대응이다.

500명이 정각에 몰리는 시험에서 처음 6.32%가 실패했다. 원인은 앱이 아니라 LB 연결 한도(768)였고, 한도를 올리자 실패가 0%가 됐다. 이때 전체 p95는 1.94초, 오픈 1초 구간 요청률은 1,509 req/s였다. 장애 시험(S1)에서는 파드가 1개일 때 파드 삭제로 31초 동안 요청 16.34%가 실패했고, 파드를 3개 이상 두고 PDB를 걸자 0%가 됐다. 워커 노드를 막아도 27,001건 중 1건만 실패했다. 바이너리 로그 시점 복구는 사고 시각의 행 수(951/3,295)와 정확히 맞았고 복구에 1.5초 걸렸다(데이터 71 KB 기준). 정적 분석은 Trivy K8s 14건을 2건으로 줄였고 Gitleaks와 TFLint는 0건이다.

못 푼 문제도 있다. 신청 쓰기가 좌석 한 행에 직렬화돼서 500명일 때 신청 p95가 시험마다 2.9~10.5초로 흔들렸고, 앱을 바꾸지 않고는 줄이지 못했다. 컨트롤 플레인, DB, LB는 단일 장애점으로 남겼다.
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
