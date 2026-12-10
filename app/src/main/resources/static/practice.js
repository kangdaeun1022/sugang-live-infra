(() => {
  const root = document.getElementById('practice');
  if (!root) return;

  const attemptId = root.dataset.attemptId;
  const opensAt = Number(root.dataset.opensAt);
  const closesAt = Number(root.dataset.closesAt);
  const total = Number(root.dataset.total);
  let applied = Number(root.dataset.applied);
  let finished = false;

  const countdown = document.getElementById('countdown');
  const sync = document.getElementById('sync');
  const message = document.getElementById('message');
  const resultUrl = `/attempts/${attemptId}/result`;

  ServerClock.init(Number(root.dataset.serverNow));

  function tick() {
    const now = ServerClock.now();
    if (now < opensAt) {
      countdown.textContent = `${((opensAt - now) / 1000).toFixed(1)}초 후 오픈`;
    } else if (now < closesAt) {
      countdown.textContent = '수강신청 진행 중';
    } else {
      countdown.textContent = '신청 시간 종료';
      finish();
    }
  }

  function show(text, ok) {
    message.textContent = text;
    message.className = 'message ' + (ok ? 'ok' : 'bad');
  }

  async function apply(row) {
    if (finished || row.classList.contains('done')) return;
    const res = await fetch(`/api/attempts/${attemptId}/apply?courseId=${row.dataset.courseId}`, { method: 'POST' });
    const body = await res.json();
    show(body.message, body.result === 'SUCCESS');
    if (body.result === 'SUCCESS') {
      row.classList.add('done');
      applied += 1;
      if (applied === total) finish();
    }
  }

  async function finish() {
    if (finished) return;
    finished = true;
    await fetch(`/api/attempts/${attemptId}/finish`, { method: 'POST' });
    location.href = resultUrl;
  }

  document.querySelectorAll('.apply tbody tr').forEach((row) => {
    row.addEventListener('dblclick', () => apply(row));
    row.querySelector('.apply-btn').addEventListener('click', (e) => {
      e.stopPropagation();
      apply(row);
    });
  });
  document.getElementById('finish').addEventListener('click', finish);

  ServerClock.sync()
    .then((error) => { sync.textContent = `서버 시각 보정 완료 (오차 ±${error}ms)`; })
    .catch(() => { sync.textContent = '서버 시각 보정 실패, 페이지 시각 사용'; });
  setInterval(tick, 100);
  tick();
})();
