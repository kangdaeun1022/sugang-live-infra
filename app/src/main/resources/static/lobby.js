(function () {
  var d = document.getElementById('lobby').dataset;
  var opensAt = Number(d.opensAt);
  var closesAt = Number(d.closesAt);
  var joined = d.joined === 'true';
  var base = '/rounds/' + d.code;
  var countdown = document.getElementById('countdown');
  var moved = false;

  ServerClock.init(Number(d.serverNow));
  document.getElementById('opensAtText').textContent = new Date(opensAt).toLocaleString('ko-KR');
  var invite = document.getElementById('inviteUrl');
  invite.value = location.origin + base + '?ref=invite';
  document.getElementById('copyInvite').addEventListener('click', function () {
    navigator.clipboard.writeText(invite.value).then(function () { invite.select(); });
  });

  function left(ms) {
    var s = Math.max(0, Math.ceil(ms / 1000));
    var h = Math.floor(s / 3600), m = Math.floor(s % 3600 / 60), sec = s % 60;
    return (h ? h + '시간 ' : '') + (h || m ? m + '분 ' : '') + sec + '초';
  }

  function tick() {
    var now = ServerClock.now();
    if (now >= closesAt) {
      countdown.textContent = '라운드 종료';
      if (!moved) { moved = true; location.href = base + '/result'; }
    } else if (now >= opensAt) {
      countdown.textContent = '수강신청 진행 중';
      if (joined && !moved) { moved = true; location.href = base + '/play'; }
    } else {
      countdown.textContent = left(opensAt - now) + ' 후 오픈';
      if (joined && !moved && opensAt - now <= 10000) { moved = true; location.href = base + '/play'; }
    }
  }

  // 참가자 수는 5초마다 갱신한다. 정각 5초 전이 지나면 이 요청이 정원을 확정시킨다.
  function poll() {
    fetch('/api' + base + '/status', { cache: 'no-store' })
      .then(function (res) { return res.json(); })
      .then(function (body) { document.getElementById('participants').textContent = body.participants; })
      .catch(function () {});
  }

  ServerClock.sync()
    .then(function (error) { document.getElementById('sync').textContent = '서버 시각 보정 완료 (오차 ±' + error + 'ms)'; })
    .catch(function () {});
  setInterval(tick, 200);
  setInterval(poll, 5000);
  tick();
})();
