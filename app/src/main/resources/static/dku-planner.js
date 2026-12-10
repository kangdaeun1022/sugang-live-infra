(function () {
  var root = document.getElementById('planner');
  var data = root.dataset;
  var mode = data.mode;
  var opensAt = Number(data.opensAt);
  var closesAt = Number(data.closesAt);
  var total = Number(data.total);
  var busy = false;
  var queue = [];
  var finished = false;
  var closed = false;

  var countdown = document.getElementById('countdown');
  var sync = document.getElementById('sync');
  var appliedTbody = document.getElementById('appliedTbody');
  var emptyRow = document.getElementById('emptyAppRow');

  ServerClock.init(Number(data.serverNow));

  function courseRow(courseId) {
    return document.querySelector('#courseTbody tr[data-course-id="' + courseId + '"]');
  }

  // "월4,5/수4,5(1공201)" -> [[1,4],[1,5],[3,4],[3,5]]
  function slots(schedule) {
    var days = '월화수목금토';
    var result = [];
    (schedule || '').split('(')[0].split('/').forEach(function (block) {
      block = block.trim();
      var day = days.indexOf(block.charAt(0)) + 1;
      if (day < 1) return;
      block.substring(1).split(',').forEach(function (p) {
        var period = parseInt(p, 10);
        if (period >= 1 && period <= 24) result.push([day, period]);
      });
    });
    return result;
  }

  function refreshSummary() {
    var rows = appliedTbody.querySelectorAll('tr[data-course-id]');
    var credit = 0;
    document.querySelectorAll('#tkcrsAplTmtblTbl tbody td').forEach(function (td) { td.classList.remove('cell_select'); });
    rows.forEach(function (row) {
      var course = courseRow(row.dataset.courseId);
      credit += Number(course.dataset.credit);
      slots(course.dataset.schedule).forEach(function (s) {
        document.querySelectorAll('#tkcrsAplTmtblTbl tbody tr')[s[1] - 1].children[s[0]].classList.add('cell_select');
      });
    });
    document.getElementById('totalCount').textContent = rows.length;
    document.getElementById('totalCredit').textContent = credit;
    emptyRow.hidden = rows.length > 0;
  }

  function addApplied(courseId) {
    var course = courseRow(courseId);
    if (!course || appliedTbody.querySelector('tr[data-course-id="' + courseId + '"]')) return;
    course.classList.add('applied');
    var row = document.createElement('tr');
    row.dataset.courseId = courseId;
    var del = document.createElement('td');
    if (data.cancelUrl) {
      var link = document.createElement('a');
      link.href = 'javascript:void(0);';
      link.className = 'btn btn_inner btn_del';
      link.innerHTML = '<span class="btn_txt">삭제</span>';
      link.addEventListener('click', function () { cancel(courseId); });
      del.appendChild(link);
    }
    row.appendChild(del);
    ['code', 'division', 'name', 'credit', 'professor', 'schedule'].forEach(function (key) {
      var td = document.createElement('td');
      td.textContent = course.dataset[key];
      row.appendChild(td);
    });
    appliedTbody.appendChild(row);
    refreshSummary();
  }

  function removeApplied(courseId) {
    var row = appliedTbody.querySelector('tr[data-course-id="' + courseId + '"]');
    if (row) row.remove();
    courseRow(courseId).classList.remove('applied');
    refreshSummary();
  }

  function updateSeat(courseId, body) {
    if (body.limit == null) return;
    var course = courseRow(courseId);
    var full = body.applied >= body.limit;
    course.querySelector('.applied-count').textContent = body.applied;
    course.querySelector('.limit-count').textContent = body.limit;
    var flag = course.querySelector('.full-flag');
    flag.textContent = full ? 'Y' : 'N';
    flag.classList.toggle('is-full', full);
  }

  function post(url) {
    return fetch(url, { method: 'POST' }).then(function (res) { return res.json(); });
  }

  // 앞 신청의 응답을 기다리는 동안 누른 과목은 버리지 않고 줄 세운다.
  // 버리면 사용자는 눌렀다고 생각하는데 요청이 안 나가고, 다시 누르는 사이 자리가 사라진다(docs/decisions/003).
  function apply(courseId) {
    if (finished || appliedTbody.querySelector('tr[data-course-id="' + courseId + '"]')) return;
    if (busy) {
      if (queue.indexOf(courseId) < 0) {
        queue.push(courseId);
        courseRow(courseId).classList.add('queued');
        sync.textContent = '앞 신청 처리 중 · 대기 ' + queue.length + '건';
      }
      return;
    }
    busy = true;
    post(data.applyUrl + '?courseId=' + courseId).then(function (body) {
      updateSeat(courseId, body);
      if (body.result === 'SUCCESS') addApplied(courseId);
      var done = mode === 'record' && appliedTbody.querySelectorAll('tr[data-course-id]').length === total;
      $.alert(body.message || '요청을 처리하지 못했습니다.', function () {
        busy = false;
        if (done) finish();
        else next();
      });
    }).catch(function () {
      busy = false;
      $.alert('서버와 연결되지 않았습니다. 다시 시도해 주세요.', next);
    });
  }

  function next() {
    if (!queue.length) return;
    var courseId = queue.shift();
    courseRow(courseId).classList.remove('queued');
    sync.textContent = queue.length ? '대기 ' + queue.length + '건' : '';
    apply(courseId);
  }

  function cancel(courseId) {
    $.confirm('삭제하시겠습니까?', function () {
      post(data.cancelUrl + '?courseId=' + courseId).then(function (body) {
        if (body.deleted) removeApplied(courseId);
      });
    });
  }

  function finish() {
    if (finished) return;
    finished = true;
    if (data.finishUrl) {
      post(data.finishUrl).finally(function () { location.href = data.resultUrl; });
    } else {
      location.href = data.resultUrl;
    }
  }

  function tick() {
    var now = ServerClock.now();
    if (now < opensAt) {
      countdown.textContent = ((opensAt - now) / 1000).toFixed(1) + '초 후 오픈';
    } else if (now < closesAt) {
      var left = Math.ceil((closesAt - now) / 1000);
      countdown.textContent = '수강신청 진행 중 · 마감까지 ' + Math.floor(left / 60) + '분 ' + (left % 60) + '초';
    } else if (!closed) {
      closed = true;
      countdown.textContent = '신청 시간 종료';
      var link = document.getElementById('resultLink');
      if (link) link.hidden = false;
      if (mode === 'record') {
        finish();
      } else {
        // 마감 직후 모두가 한꺼번에 결과 화면으로 몰리지 않게 1~3초 흩어서 이동한다.
        setTimeout(finish, 1000 + Math.random() * 2000);
      }
    }
  }

  document.querySelectorAll('#courseTbody tr.course-row').forEach(function (row) {
    row.addEventListener('dblclick', function () { apply(row.dataset.courseId); });
  });
  var finishButton = document.getElementById('finish');
  if (finishButton) finishButton.addEventListener('click', finish);

  (window.APPLIED_IDS || []).forEach(function (id) { addApplied(String(id)); });
  refreshSummary();

  ServerClock.sync()
    .then(function (error) { sync.textContent = '서버 시각 보정 완료 (오차 ±' + error + 'ms)'; })
    .catch(function () { sync.textContent = '서버 시각 보정 실패, 페이지 시각 사용'; });
  // 정원은 정각 5초 전 참가자 수로 정한다. 대기실은 10초 전에 이 화면으로 넘어오므로 여기서 한 번 상태를 불러 정원 확정을 부른다.
  // 모두가 같은 순간에 부르지 않게 4~5초 전 사이로 흩는다.
  if (data.statusUrl) {
    var untilFix = opensAt - 5000 - ServerClock.now();
    if (untilFix > -5000) {
      setTimeout(function () { fetch(data.statusUrl, { cache: 'no-store' }); }, Math.max(0, untilFix) + Math.random() * 1000);
    }
  }

  setInterval(tick, 100);
  tick();
})();
