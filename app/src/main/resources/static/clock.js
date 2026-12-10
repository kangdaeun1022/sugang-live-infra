// 서버(DB) 시각 보정. 페이지에 박힌 서버 시각은 전송 시간만큼 늦어서 /api/time으로 다시 맞춘다.
window.ServerClock = (function () {
  var offset = 0;
  return {
    // 측정용: 처음 페이지 값으로 맞춘 오프셋과 보정 후 오프셋을 남긴다(docs/decisions/004).
    initialOffset: null,
    syncedOffset: null,
    oneWayMs: 0,
    init: function (serverNowMs) {
      offset = serverNowMs - Date.now();
      this.initialOffset = offset;
    },
    now: function () {
      return Date.now() + offset;
    },
    // 여러 번 재서 왕복이 가장 짧은 값을 쓴다. 지연이 가장 덜 섞인 표본이라서. 오차 범위(ms)를 돌려준다.
    sync: async function () {
      var best = null;
      for (var i = 0; i < 5; i++) {
        var t0 = Date.now();
        var res = await fetch('/api/time', { cache: 'no-store' });
        var body = await res.json();
        var t1 = Date.now();
        var rtt = t1 - t0;
        if (!best || rtt < best.rtt) best = { rtt: rtt, offset: body.now + rtt / 2 - t1 };
      }
      offset = best.offset;
      this.syncedOffset = offset;
      // 내 요청이 서버에 닿는 데 걸리는 시간 추정(왕복의 절반). 화면을 "도착 시각" 기준으로 보여줄 때 쓴다.
      this.oneWayMs = best.rtt / 2;
      return Math.ceil(best.rtt / 2);
    }
  };
})();
