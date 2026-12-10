// 결과 공유 카드. 서버는 이미지를 만들지 않고 브라우저 Canvas로 그린다.
window.drawResultCard = function (canvas, download, card) {
  var g = canvas.getContext('2d');
  g.fillStyle = '#1f5fbf';
  g.fillRect(0, 0, 600, 750);
  g.fillStyle = '#ffffff';
  g.font = 'bold 30px sans-serif';
  g.fillText(card.title, 40, 80);
  g.font = '22px sans-serif';
  g.fillText(card.nickname, 40, 120);
  card.lines.forEach(function (line, i) {
    var y = 220 + i * 110;
    g.font = '22px sans-serif';
    g.fillText(line[0], 40, y);
    g.font = 'bold 48px sans-serif';
    g.fillText(line[1], 40, y + 54);
  });
  g.font = '20px sans-serif';
  g.fillText(card.url, 40, 710);
  download.href = canvas.toDataURL('image/png');
};

window.formatOffset = function (ms) {
  return ms == null ? '-' : '+' + (ms / 1000).toFixed(3) + '초';
};
