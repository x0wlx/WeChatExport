(function () {
  'use strict';
  var dataNode = document.getElementById('chat-data');
  var list = document.getElementById('chat');
  var query = document.getElementById('q');
  var sentinel = document.getElementById('sentinel');
  var lightbox = document.getElementById('lb');
  var lightboxImage = document.getElementById('lbi');
  var all = [];
  try {
    all = JSON.parse(dataNode ? dataNode.textContent : '[]');
    if (!Array.isArray(all)) all = [];
  } catch (e) {
    all = [];
  }

  var batchSize = 150;
  var matches = all;
  var cursor = 0;
  var lastDay = '';

  function esc(value) {
    return String(value == null ? '' : value)
      .replace(/&/g, '&amp;')
      .replace(/</g, '&lt;')
      .replace(/>/g, '&gt;')
      .replace(/"/g, '&quot;')
      .replace(/'/g, '&#39;');
  }

  function text(value) {
    return esc(value).replace(/\n/g, '<br>');
  }

  function href(value) {
    var valueString = String(value == null ? '' : value);
    return /^https?:\/\//i.test(valueString) ? valueString : '#';
  }

  function card(kind, body, foot) {
    return '<div class="card card-' + kind + '">' + body
      + (foot ? '<div class="card-foot">' + esc(foot) + '</div>' : '')
      + '</div>';
  }

  function messageBody(message) {
    var kind = message.kind || 'text';
    if (kind === 'system') {
      return '<div class="sys-row"><span class="sys-pill">' + text(message.text) + '</span></div>';
    }

    var cls = message.send ? 'me' : 'other';
    var time = String(message.time || '');
    var shortTime = time.length >= 19 ? time.substring(11, 16) : time;
    var row = '<div class="row ' + cls + '">'
      + '<div class="meta">' + esc(message.who || '') + ' · ' + esc(shortTime) + '</div>';

    if (kind === 'quote') {
      row += '<div class="bubble">';
      if (message.text) row += '<div class="reply-main">' + text(message.text) + '</div>';
      row += '<div class="quote-box">';
      if (message.sender) row += '<b>' + esc(message.sender) + '</b>: ';
      row += text(message.quote || '[引用消息]') + '</div></div></div>';
      return row;
    }

    if (kind === 'image') {
      var imagePath = String(message.src || '');
      row += '<div class="img-wrap"><img class="chat-img" loading="lazy" decoding="async" src="'
        + esc(imagePath) + '" alt="图片" onclick="openImg(this.src)">';
      if (message.thumb) row += '<div class="img-cap">仅本地缩略图（原图已过期或未下载）</div>';
      return row + '</div></div>';
    }
    if (kind === 'missing') {
      return row + '<div class="bubble img-miss">' + text(message.text || '[图片已过期且本地无缓存]') + '</div></div>';
    }
    if (kind === 'redpacket') {
      return row + card('redpacket', '<div class="rp-top"><div class="rp-icon">¥</div><div class="rp-info">'
        + '<div class="rp-title">' + esc(message.text || '恭喜发财，大吉大利') + '</div>'
        + '<div class="rp-sub">' + esc(message.detail || '查看红包') + '</div></div></div>', '微信红包') + '</div>';
    }
    if (kind === 'transfer') {
      return row + card('transfer', '<div class="rp-top"><div class="tr-icon">⇄</div><div class="rp-info">'
        + '<div class="rp-title">' + esc(message.text || '微信转账') + '</div>'
        + '<div class="rp-sub">' + esc(message.detail || '') + '</div></div></div>', '微信转账') + '</div>';
    }
    if (kind === 'voice') {
      var seconds = Number(message.seconds) || 0;
      var width = Math.min(200, Math.max(76, 68 + seconds * 5));
      return row + '<div class="bubble voice-bubble"><div class="voice-bar" style="width:' + width + 'px">'
        + '<span class="voice-ico">)))</span><span>' + (seconds > 0 ? seconds + "''" : '语音')
        + '</span></div><div class="voice-txt' + (message.text ? '' : ' voice-empty') + '">'
        + (message.text ? text(message.text) : '（微信内未转文字）') + '</div></div></div>';
    }
    if (kind === 'file') {
      return row + card('file', '<div class="file-body"><div class="file-meta">'
        + '<div class="file-title">' + esc(message.text || '文件') + '</div>'
        + '<div class="file-size">' + esc(message.detail || '微信文件') + '</div></div>'
        + '<div class="file-badge">' + esc(message.ext || 'FILE') + '</div></div>', '微信文件') + '</div>';
    }
    if (kind === 'contact') {
      return row + card('contact', '<div class="file-body"><div class="contact-ava">名</div><div class="file-meta">'
        + '<div class="file-title">' + esc(message.text || '联系人名片') + '</div>'
        + '<div class="file-size">' + esc(message.detail || '') + '</div></div></div>', '个人名片') + '</div>';
    }
    if (kind === 'loc') {
      return row + card('loc', '<div class="file-body"><div class="loc-ico">📍</div><div class="file-meta">'
        + '<div class="file-title">' + esc(message.text || '位置分享') + '</div>'
        + '<div class="file-size">' + esc(message.detail || '') + '</div></div></div>', '位置') + '</div>';
    }
    if (kind === 'link') {
      var title = message.text || '链接 / 卡片';
      var link = href(message.href);
      var linkTitle = link === '#' ? '<div class="link-title">' + esc(title) + '</div>'
        : '<a class="link-title" target="_blank" rel="noopener noreferrer" href="' + esc(link) + '">' + esc(title) + '</a>';
      var description = message.detail && message.detail !== title
        ? '<div class="link-des">' + esc(message.detail) + '</div>' : '';
      return row + '<div class="card card-link">' + linkTitle + description
        + '<div class="card-foot">' + esc(message.source || '链接 / 卡片') + '</div></div></div>';
    }

    return row + '<div class="bubble">' + text(message.text || '') + '</div></div>';
  }

  function appendMessages(start, end) {
    var fragment = document.createDocumentFragment();
    for (var index = start; index < end; index++) {
      var message = matches[index];
      var day = String(message.time || '').substring(0, 10);
      if (day && day !== lastDay) {
        lastDay = day;
        var separator = document.createElement('div');
        separator.className = 'day-sep';
        separator.innerHTML = '<span>' + esc(day) + '</span>';
        fragment.appendChild(separator);
      }
      var holder = document.createElement('div');
      holder.innerHTML = messageBody(message);
      while (holder.firstChild) fragment.appendChild(holder.firstChild);
    }
    list.appendChild(fragment);
    cursor = end;
  }

  function renderNext() {
    if (cursor >= matches.length) return;
    appendMessages(cursor, Math.min(cursor + batchSize, matches.length));
  }

  function resetResults() {
    list.textContent = '';
    cursor = 0;
    lastDay = '';
    renderNext();
  }

  for (var i = 0; i < all.length; i++) {
    var item = all[i];
    item._search = [item.time, item.who, item.text, item.detail, item.sender, item.quote, item.source]
      .join(' ').toLocaleLowerCase();
  }

  if (query) {
    query.addEventListener('input', function () {
      var term = query.value.trim().toLocaleLowerCase();
      matches = term ? all.filter(function (item) { return item._search.indexOf(term) !== -1; }) : all;
      resetResults();
    });
  }

  if (typeof IntersectionObserver === 'function' && sentinel) {
    new IntersectionObserver(function (entries) {
      if (entries.some(function (entry) { return entry.isIntersecting; })) renderNext();
    }, { rootMargin: '800px 0px' }).observe(sentinel);
  }

  window.openImg = function (source) {
    if (!lightbox || !lightboxImage) return;
    lightboxImage.src = source;
    lightbox.style.display = 'flex';
  };
  if (lightbox) lightbox.addEventListener('click', function () { lightbox.style.display = 'none'; });
  if (lightboxImage) lightboxImage.addEventListener('click', function (event) { event.stopPropagation(); });
  resetResults();
}());
