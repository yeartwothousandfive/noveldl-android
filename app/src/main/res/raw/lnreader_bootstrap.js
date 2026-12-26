(function(global) {
  'use strict';

  // --- Minimal console & timers ---
  if (typeof global.console === 'undefined') {
    global.console = {
      log: function() {},
      info: function() {},
      warn: function() {},
      error: function() {},
      debug: function() {},
    };
  }
  if (typeof global.setTimeout === 'undefined') {
    global.setTimeout = function(fn) {
      if (typeof fn === 'function') fn();
      return 0;
    };
    global.clearTimeout = function() {};
  }

  // --- Base64 helpers (atob / btoa) ---
  var B64_CHARS = 'ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/=';
  global.btoa = function(input) {
    var str = String(input);
    var output = '';
    for (var block = 0, charCode, i = 0, map = B64_CHARS;
      str.charAt(i | 0) || (map = '=', i % 1);
      output += map.charAt(63 & block >> 8 - i % 1 * 8)
    ) {
      charCode = str.charCodeAt(i += 3 / 4);
      if (charCode > 0xFF) throw new Error('btoa failed: character out of Latin1 range');
      block = block << 8 | charCode;
    }
    return output;
  };
  global.atob = function(input) {
    var str = String(input).replace(/=+$/, '').replace(/\s+/g, '');
    if (str.length % 4 === 1) throw new Error('atob failed: invalid base64 string');
    var output = '';
    for (var bc = 0, bs = 0, buffer, i = 0; (buffer = str.charAt(i++));
      ~buffer && (bs = bc % 4 ? bs * 64 + buffer : buffer, bc++ % 4)
        ? (output += String.fromCharCode(255 & bs >> (-2 * bc & 6))) : 0
    ) {
      buffer = B64_CHARS.indexOf(buffer);
    }
    return output;
  };

  // --- Headers, FormData, URLSearchParams, URL ---
  function Headers(init) {
    this._map = Object.create(null);
    if (init instanceof Headers) {
      var self = this;
      init.forEach(function(v, k) { self.set(k, v); });
    } else if (Array.isArray(init)) {
      for (var i = 0; i < init.length; i++) {
        if (init[i] && init[i].length >= 2) this.append(init[i][0], init[i][1]);
      }
    } else if (init && typeof init === 'object') {
      var keys = Object.keys(init);
      for (var j = 0; j < keys.length; j++) {
        this.set(keys[j], init[keys[j]]);
      }
    }
  }
  Headers.prototype.set = function(name, value) {
    this._map[String(name).toLowerCase()] = String(value);
  };
  Headers.prototype.append = function(name, value) {
    var k = String(name).toLowerCase();
    this._map[k] = k in this._map ? (this._map[k] + ', ' + String(value)) : String(value);
  };
  Headers.prototype.get = function(name) {
    var k = String(name).toLowerCase();
    return k in this._map ? this._map[k] : null;
  };
  Headers.prototype.has = function(name) {
    return String(name).toLowerCase() in this._map;
  };
  Headers.prototype.delete = function(name) {
    delete this._map[String(name).toLowerCase()];
  };
  Headers.prototype.forEach = function(cb, thisArg) {
    var keys = Object.keys(this._map);
    for (var i = 0; i < keys.length; i++) {
      cb.call(thisArg, this._map[keys[i]], keys[i], this);
    }
  };
  Headers.prototype.entries = function() {
    var self = this;
    return Object.keys(this._map).map(function(k) { return [k, self._map[k]]; });
  };
  Headers.prototype.toObject = function() {
    var out = {};
    var keys = Object.keys(this._map);
    for (var i = 0; i < keys.length; i++) out[keys[i]] = this._map[keys[i]];
    return out;
  };
  global.Headers = Headers;

  function FormData() {
    this._fields = [];
  }
  FormData.prototype.append = function(name, value) {
    this._fields.push({ name: String(name), value: String(value) });
  };
  FormData.prototype.set = function(name, value) {
    var key = String(name);
    this._fields = this._fields.filter(function(f) { return f.name !== key; });
    this._fields.push({ name: key, value: String(value) });
  };
  FormData.prototype.get = function(name) {
    var key = String(name);
    for (var i = 0; i < this._fields.length; i++) {
      if (this._fields[i].name === key) return this._fields[i].value;
    }
    return null;
  };
  FormData.prototype.getAll = function(name) {
    var key = String(name);
    return this._fields.filter(function(f) { return f.name === key; }).map(function(f) { return f.value; });
  };
  FormData.prototype.has = function(name) {
    return this.get(name) !== null;
  };
  FormData.prototype.delete = function(name) {
    var key = String(name);
    this._fields = this._fields.filter(function(f) { return f.name !== key; });
  };
  FormData.prototype.forEach = function(cb, thisArg) {
    for (var i = 0; i < this._fields.length; i++) {
      cb.call(thisArg, this._fields[i].value, this._fields[i].name, this);
    }
  };
  global.FormData = FormData;

  function URLSearchParams(init) {
    this._pairs = [];
    if (typeof init === 'string') {
      var s = init.charAt(0) === '?' ? init.slice(1) : init;
      if (s.length > 0) {
        var parts = s.split('&');
        for (var i = 0; i < parts.length; i++) {
          var eq = parts[i].indexOf('=');
          var k = eq >= 0 ? parts[i].slice(0, eq) : parts[i];
          var v = eq >= 0 ? parts[i].slice(eq + 1) : '';
          this._pairs.push([decodeURIComponent(k.replace(/\+/g, ' ')), decodeURIComponent(v.replace(/\+/g, ' '))]);
        }
      }
    } else if (init instanceof URLSearchParams) {
      this._pairs = init._pairs.map(function(p) { return [p[0], p[1]]; });
    } else if (Array.isArray(init)) {
      for (var j = 0; j < init.length; j++) {
        this._pairs.push([String(init[j][0]), String(init[j][1])]);
      }
    } else if (init && typeof init === 'object') {
      var keys = Object.keys(init);
      for (var m = 0; m < keys.length; m++) {
        this._pairs.push([keys[m], String(init[keys[m]])]);
      }
    }
  }
  URLSearchParams.prototype.append = function(k, v) { this._pairs.push([String(k), String(v)]); };
  URLSearchParams.prototype.set = function(k, v) {
    var key = String(k);
    this._pairs = this._pairs.filter(function(p) { return p[0] !== key; });
    this._pairs.push([key, String(v)]);
  };
  URLSearchParams.prototype.get = function(k) {
    var key = String(k);
    for (var i = 0; i < this._pairs.length; i++) if (this._pairs[i][0] === key) return this._pairs[i][1];
    return null;
  };
  URLSearchParams.prototype.getAll = function(k) {
    var key = String(k);
    return this._pairs.filter(function(p) { return p[0] === key; }).map(function(p) { return p[1]; });
  };
  URLSearchParams.prototype.has = function(k) { return this.get(k) !== null; };
  URLSearchParams.prototype.delete = function(k) {
    var key = String(k);
    this._pairs = this._pairs.filter(function(p) { return p[0] !== key; });
  };
  URLSearchParams.prototype.toString = function() {
    return this._pairs.map(function(p) {
      return encodeURIComponent(p[0]) + '=' + encodeURIComponent(p[1]);
    }).join('&');
  };
  URLSearchParams.prototype.forEach = function(cb, thisArg) {
    for (var i = 0; i < this._pairs.length; i++) cb.call(thisArg, this._pairs[i][1], this._pairs[i][0], this);
  };
  global.URLSearchParams = URLSearchParams;

  function URL(url, base) {
    var full = String(url);
    if (base && !/^[a-zA-Z][a-zA-Z0-9+.-]*:/.test(full)) {
      var baseStr = String(base);
      var mBase = baseStr.match(/^([a-zA-Z][a-zA-Z0-9+.-]*:\/\/[^/?#]+)(\/[^?#]*)?/);
      if (mBase) {
        if (full.indexOf('//') === 0) {
          full = baseStr.split(':')[0] + ':' + full;
        } else if (full.charAt(0) === '/') {
          full = mBase[1] + full;
        } else {
          var dir = (mBase[2] || '/').replace(/[^/]*$/, '');
          full = mBase[1] + dir + full;
        }
      }
    }
    var m = full.match(/^([a-zA-Z][a-zA-Z0-9+.-]*:)\/\/([^/?#]*)([^?#]*)(\?[^#]*)?(#.*)?$/);
    if (!m) throw new TypeError('Invalid URL: ' + full);
    this.protocol = m[1].toLowerCase();
    this.host = m[2];
    var hostParts = this.host.split(':');
    this.hostname = hostParts[0];
    this.port = hostParts[1] || '';
    this.origin = this.protocol + '//' + this.host;
    this.pathname = m[3] || '/';
    this._search = m[4] || '';
    this.hash = m[5] || '';
    this.searchParams = new URLSearchParams(this._search);
  }
  Object.defineProperty(URL.prototype, 'search', {
    get: function() {
      var s = this.searchParams.toString();
      return s ? '?' + s : '';
    },
    set: function(val) {
      this.searchParams = new URLSearchParams(String(val || ''));
    },
  });
  Object.defineProperty(URL.prototype, 'href', {
    get: function() {
      return this.origin + this.pathname + this.search + this.hash;
    },
  });
  URL.prototype.toString = function() { return this.href; };
  global.URL = URL;

  // --- @libs/fetch ---
  function normalizeHeaders(headers) {
    var out = {};
    if (!headers) return out;
    if (headers instanceof Headers) return headers.toObject();
    if (Array.isArray(headers)) {
      for (var i = 0; i < headers.length; i++) {
        if (headers[i] && headers[i].length >= 2) out[String(headers[i][0])] = String(headers[i][1]);
      }
      return out;
    }
    var keys = Object.keys(headers);
    for (var j = 0; j < keys.length; j++) {
      if (headers[keys[j]] !== undefined && headers[keys[j]] !== null) {
        out[keys[j]] = String(headers[keys[j]]);
      }
    }
    return out;
  }

  function buildResponseObject(raw) {
    var headers = new Headers(raw.headers || {});
    var bodyText = raw.bodyText || '';
    var resp = {
      ok: !!raw.ok,
      status: raw.status || 0,
      statusText: raw.statusText || '',
      url: raw.url || '',
      headers: headers,
      redirected: false,
      text: function() { return Promise.resolve(bodyText); },
      json: function() {
        return Promise.resolve().then(function() {
          try {
            return JSON.parse(bodyText);
          } catch (e) {
            var trimmed = bodyText.trim();
            var looksLikeHtml = trimmed.charAt(0) === '<';
            var statusLabel = resp.status > 0
              ? ('HTTP ' + resp.status + (resp.statusText ? (' ' + resp.statusText) : ''))
              : '';
            var msg;
            if (!resp.ok && statusLabel) {
              msg = statusLabel + (looksLikeHtml ? ' (expected JSON, received HTML)' : ' (invalid JSON response)');
            } else if (looksLikeHtml) {
              msg = 'Invalid JSON response (received HTML instead of JSON)';
            } else {
              msg = 'Invalid JSON response: ' + e.message;
            }
            var err = new SyntaxError(msg);
            if (resp.status > 0) err.status = resp.status;
            if (resp.url) err.url = resp.url;
            throw err;
          }
        });
      },
      blob: function() { return Promise.resolve({ text: function() { return Promise.resolve(bodyText); } }); },
      clone: function() { return buildResponseObject(raw); },
    };
    return resp;
  }

  async function fetchApi(url, init, encoding) {
    var opts = init || {};
    var payload = {
      url: String(url),
      method: opts.method ? String(opts.method) : 'GET',
      headers: normalizeHeaders(opts.headers),
      encoding: encoding || null,
    };
    if (opts.body instanceof FormData) {
      payload.formFields = opts.body._fields;
    } else if (opts.body instanceof URLSearchParams) {
      payload.body = opts.body.toString();
      if (!payload.headers['Content-Type'] && !payload.headers['content-type']) {
        payload.headers['Content-Type'] = 'application/x-www-form-urlencoded;charset=UTF-8';
      }
    } else if (opts.body !== undefined && opts.body !== null) {
      payload.body = typeof opts.body === 'string' ? opts.body : String(opts.body);
    }

    var rawJson = await __native_fetch(JSON.stringify(payload));
    var parsed = JSON.parse(rawJson);
    if (parsed.error && parsed.status === 0) {
      throw new Error(parsed.error);
    }
    return buildResponseObject(parsed);
  }

  async function fetchText(url, init, encoding) {
    try {
      var res = await fetchApi(url, init, encoding);
      if (!res.ok) return '';
      return await res.text();
    } catch (_) {
      return '';
    }
  }

  async function fetchProto() {
    throw new Error('fetchProto is not supported in NovelDL runtime.');
  }

  global.fetch = function(url, init) { return fetchApi(url, init); };

  // --- @libs/novelStatus ---
  var NovelStatus = {
    Unknown: 'Unknown',
    Ongoing: 'Ongoing',
    Completed: 'Completed',
    Licensed: 'Licensed',
    PublishingFinished: 'Publishing Finished',
    Cancelled: 'Cancelled',
    OnHiatus: 'On Hiatus',
    Inactive: 'Inactive',
  };

  // --- @libs/filterInputs ---
  var FilterTypes = {
    TextInput: 'Text',
    Picker: 'Picker',
    CheckboxGroup: 'Checkbox',
    Switch: 'Switch',
    ExcludableCheckboxGroup: 'XCheckbox',
    MultiText: 'MultiText',
  };

  // --- @libs/pluginError ---
  var PluginError = {
    Captcha: 'Captcha error, please open in webview',
    Cloudflare: 'Cloudflare is blocking requests. Try again later.',
    RateLimited: 'Too many requests (429). Please try again later.',
    NotFound: 'Content not found (404), it may have been removed from this source.',
    NovelNotFound: 'Novel not found (404), it may have been removed from this source.',
    ChapterNotFound: 'Chapter not found (404), it may have been removed from this source.',
    AuthRequired: 'Authentication required. Please log in via WebView.',
    EmptyContent: 'No readable content was found.',
    InvalidResponse: 'Invalid response from source.',
    NetworkError: 'Could not reach site, please try to open in webview.',
  };

  var STATUS_TO_CODE = {
    401: PluginError.AuthRequired,
    403: PluginError.Cloudflare,
    404: PluginError.NotFound,
    429: PluginError.RateLimited,
    503: PluginError.Cloudflare,
  };

  var CHALLENGE_TITLES = [
    'bot verification',
    'you are being redirected...',
    'un instant...',
    'one moment...',
    'just a moment...',
    'redirecting...',
    'attention required! | cloudflare',
  ];

  function createPluginError(code, options) {
    var message = (options && options.message) || code;
    var err = new Error(message);
    err.name = 'PluginError';
    err.code = code;
    if (options && options.status !== undefined) err.status = options.status;
    if (options && options.url) err.url = options.url;
    return err;
  }

  function httpError(status, message, url) {
    var code = STATUS_TO_CODE[status] || PluginError.NetworkError;
    var fallback = (code === PluginError.NetworkError && status)
      ? ('Could not reach site (' + status + '), please try to open in webview.')
      : code;
    return createPluginError(code, { status: status, message: message || fallback, url: url });
  }

  function checkResponse(response, options) {
    if (response.ok || (options && options.search && response.status === 404)) {
      return response;
    }
    if (response.status === 404 && options && options.notFoundCode) {
      throw createPluginError(options.notFoundCode, {
        status: response.status,
        message: options.message,
        url: response.url,
      });
    }
    throw httpError(response.status, options && options.message, response.url);
  }

  function isChallengeHtml(html) {
    if (!html) return false;
    var lower = String(html).toLowerCase();
    var m = lower.match(/<title[^>]*>([^<]*)<\/title>/);
    if (m) {
      var title = m[1].trim();
      for (var i = 0; i < CHALLENGE_TITLES.length; i++) {
        if (title === CHALLENGE_TITLES[i]) return true;
      }
    }
    return lower.indexOf('cf-turnstile') !== -1 ||
      lower.indexOf('cf_chl_opt') !== -1 ||
      lower.indexOf('challenge-platform') !== -1;
  }

  function assertNoChallenge(html, url) {
    if (isChallengeHtml(html)) {
      throw createPluginError(PluginError.Cloudflare, { status: 403, url: url });
    }
  }

  function isPluginError(err) {
    return !!(err && typeof err === 'object' && err.name === 'PluginError' && typeof err.code === 'string');
  }

  // --- @libs/isAbsoluteUrl ---
  function isUrlAbsolute(url) {
    if (!url) return false;
    return /^([a-z][a-z\d+\-.]*:)?\/\//i.test(String(url));
  }

  // --- urlencode ---
  function urlencodeEncode(str) {
    return encodeURIComponent(String(str == null ? '' : str));
  }
  function urlencodeDecode(str) {
    return decodeURIComponent(String(str == null ? '' : str).replace(/\+/g, ' '));
  }

  // --- @libs/storage ---
  function createStorageScope(namespace) {
    return {
      get: function(key) {
        var raw = __native_storage(JSON.stringify({ op: 'get', namespace: namespace, key: String(key) }));
        if (raw === null || raw === undefined || raw === '') return undefined;
        try { return JSON.parse(raw); } catch (_) { return raw; }
      },
      set: function(key, value, expires) {
        var expiresAtMs = null;
        if (expires instanceof Date) expiresAtMs = expires.getTime();
        else if (typeof expires === 'number') expiresAtMs = expires;
        __native_storage(JSON.stringify({
          op: 'set',
          namespace: namespace,
          key: String(key),
          valueJson: JSON.stringify(value),
          expiresAtMs: expiresAtMs,
        }));
      },
      delete: function(key) {
        __native_storage(JSON.stringify({ op: 'delete', namespace: namespace, key: String(key) }));
      },
      clearAll: function() {
        __native_storage(JSON.stringify({ op: 'clear', namespace: namespace }));
      },
      getAllKeys: function() {
        var raw = __native_storage(JSON.stringify({ op: 'keys', namespace: namespace }));
        try { return JSON.parse(raw || '[]'); } catch (_) { return []; }
      },
    };
  }

  // --- dayjs lightweight shim ---
  function pad2(n) { return n < 10 ? '0' + n : String(n); }
  function DayjsWrapper(date) {
    this._d = date instanceof Date ? new Date(date.getTime()) : new Date(date);
  }
  DayjsWrapper.prototype.isValid = function() { return !isNaN(this._d.getTime()); };
  DayjsWrapper.prototype.toDate = function() { return new Date(this._d.getTime()); };
  DayjsWrapper.prototype.toISOString = function() {
    return this.isValid() ? this._d.toISOString() : '';
  };
  DayjsWrapper.prototype.valueOf = function() { return this._d.getTime(); };
  DayjsWrapper.prototype.unix = function() { return Math.floor(this._d.getTime() / 1000); };
  DayjsWrapper.prototype.year = function() { return this._d.getFullYear(); };
  DayjsWrapper.prototype.month = function() { return this._d.getMonth(); };
  DayjsWrapper.prototype.date = function() { return this._d.getDate(); };
  DayjsWrapper.prototype.hour = function() { return this._d.getHours(); };
  DayjsWrapper.prototype.minute = function() { return this._d.getMinutes(); };
  DayjsWrapper.prototype.second = function() { return this._d.getSeconds(); };
  DayjsWrapper.prototype.add = function(value, unit) {
    var d = new Date(this._d.getTime());
    var n = Number(value) || 0;
    var u = String(unit || '').toLowerCase().replace(/s$/, '');
    if (u === 'y' || u === 'year') d.setFullYear(d.getFullYear() + n);
    else if (u === 'm' || u === 'month') d.setMonth(d.getMonth() + n);
    else if (u === 'w' || u === 'week') d.setDate(d.getDate() + n * 7);
    else if (u === 'd' || u === 'day') d.setDate(d.getDate() + n);
    else if (u === 'h' || u === 'hour') d.setHours(d.getHours() + n);
    else if (u === 'minute' || u === 'min') d.setMinutes(d.getMinutes() + n);
    else if (u === 'second' || u === 'sec') d.setSeconds(d.getSeconds() + n);
    else if (u === 'ms' || u === 'millisecond') d.setMilliseconds(d.getMilliseconds() + n);
    return new DayjsWrapper(d);
  };
  DayjsWrapper.prototype.subtract = function(value, unit) {
    return this.add(-(Number(value) || 0), unit);
  };
  DayjsWrapper.prototype.format = function(template) {
    if (!this.isValid()) return 'Invalid Date';
    var fmt = template || 'YYYY-MM-DDTHH:mm:ssZ';
    var d = this._d;
    return fmt
      .replace(/YYYY/g, String(d.getFullYear()))
      .replace(/YY/g, String(d.getFullYear()).slice(-2))
      .replace(/MM/g, pad2(d.getMonth() + 1))
      .replace(/M/g, String(d.getMonth() + 1))
      .replace(/DD/g, pad2(d.getDate()))
      .replace(/D/g, String(d.getDate()))
      .replace(/HH/g, pad2(d.getHours()))
      .replace(/H/g, String(d.getHours()))
      .replace(/mm/g, pad2(d.getMinutes()))
      .replace(/ss/g, pad2(d.getSeconds()));
  };
  function dayjs(input) {
    if (input === undefined || input === null) return new DayjsWrapper(new Date());
    if (input instanceof DayjsWrapper) return new DayjsWrapper(input._d);
    if (input instanceof Date) return new DayjsWrapper(input);
    if (typeof input === 'number') return new DayjsWrapper(new Date(input));
    var parsed = new Date(String(input));
    return new DayjsWrapper(parsed);
  }
  dayjs.extend = function() { return dayjs; };
  dayjs.utc = function(input) { return dayjs(input); };
  dayjs.unix = function(ts) { return new DayjsWrapper(new Date(Number(ts) * 1000)); };

  // --- Jsoup-backed cheerio ---
  function domCall(req) {
    return JSON.parse(__native_dom(JSON.stringify(req)));
  }

  function makeElementObj(desc) {
    return {
      __jsoupId: desc.id,
      type: 'tag',
      name: desc.tagName,
      tagName: desc.tagName,
      attribs: desc.attribs || {},
    };
  }

  function cheerioLoad(html, options) {
    var xmlMode = !!(options && options.xmlMode);
    var parsed = domCall({ op: 'parse', html: String(html == null ? '' : html), xmlMode: xmlMode });
    var docId = parsed.docId;

    function wrapIds(ids) {
      var list = Array.isArray(ids) ? ids.slice() : [];
      var sel = Object.create(CheerioProto);
      sel._docId = docId;
      sel._ids = list;
      sel.length = list.length;
      if (list.length > 0) {
        var descs = domCall({ op: 'descriptors', ids: list }).elements || [];
        sel._descs = descs;
        for (var i = 0; i < descs.length; i++) {
          sel[i] = makeElementObj(descs[i]);
        }
      } else {
        sel._descs = [];
      }
      return sel;
    }

    var CheerioProto = {
      find: function(selector) {
        if (!this._ids.length) return wrapIds([]);
        return wrapIds(domCall({ op: 'find', docId: this._docId, ids: this._ids, selector: String(selector) }).ids);
      },
      children: function(selector) {
        return wrapIds(domCall({ op: 'children', ids: this._ids, selector: selector ? String(selector) : null }).ids);
      },
      parent: function(selector) {
        return wrapIds(domCall({ op: 'parent', ids: this._ids, selector: selector ? String(selector) : null }).ids);
      },
      parents: function(selector) {
        return wrapIds(domCall({ op: 'parents', ids: this._ids, selector: selector ? String(selector) : null }).ids);
      },
      closest: function(selector) {
        return wrapIds(domCall({ op: 'closest', ids: this._ids, selector: String(selector) }).ids);
      },
      next: function(selector) {
        return wrapIds(domCall({ op: 'next', ids: this._ids, selector: selector ? String(selector) : null }).ids);
      },
      nextAll: function(selector) {
        return wrapIds(domCall({ op: 'nextAll', ids: this._ids, selector: selector ? String(selector) : null }).ids);
      },
      prev: function(selector) {
        return wrapIds(domCall({ op: 'prev', ids: this._ids, selector: selector ? String(selector) : null }).ids);
      },
      prevAll: function(selector) {
        return wrapIds(domCall({ op: 'prevAll', ids: this._ids, selector: selector ? String(selector) : null }).ids);
      },
      siblings: function(selector) {
        return wrapIds(domCall({ op: 'siblings', ids: this._ids, selector: selector ? String(selector) : null }).ids);
      },
      filter: function(selectorOrFn) {
        if (typeof selectorOrFn === 'function') {
          var kept = [];
          for (var i = 0; i < this.length; i++) {
            if (selectorOrFn.call(this[i], i, this[i])) kept.push(this._ids[i]);
          }
          return wrapIds(kept);
        }
        return wrapIds(domCall({ op: 'filter', ids: this._ids, selector: String(selectorOrFn) }).ids);
      },
      not: function(selectorOrFn) {
        if (typeof selectorOrFn === 'function') {
          var kept = [];
          for (var i = 0; i < this.length; i++) {
            if (!selectorOrFn.call(this[i], i, this[i])) kept.push(this._ids[i]);
          }
          return wrapIds(kept);
        }
        return wrapIds(domCall({ op: 'not', ids: this._ids, selector: String(selectorOrFn) }).ids);
      },
      has: function(selector) {
        return wrapIds(domCall({ op: 'has', ids: this._ids, selector: String(selector) }).ids);
      },
      first: function() {
        return wrapIds(this._ids.length > 0 ? [this._ids[0]] : []);
      },
      last: function() {
        return wrapIds(this._ids.length > 0 ? [this._ids[this._ids.length - 1]] : []);
      },
      eq: function(idx) {
        var n = Number(idx);
        var i = n < 0 ? this._ids.length + n : n;
        return wrapIds(i >= 0 && i < this._ids.length ? [this._ids[i]] : []);
      },
      slice: function(start, end) {
        return wrapIds(this._ids.slice(start, end));
      },
      get: function(idx) {
        if (idx === undefined) {
          var arr = [];
          for (var i = 0; i < this.length; i++) arr.push(this[i]);
          return arr;
        }
        var n = Number(idx);
        var i2 = n < 0 ? this.length + n : n;
        return i2 >= 0 && i2 < this.length ? this[i2] : undefined;
      },
      toArray: function() {
        return this.get();
      },
      each: function(fn) {
        for (var i = 0; i < this.length; i++) {
          var res = fn.call(this[i], i, this[i]);
          if (res === false) break;
        }
        return this;
      },
      map: function(fn) {
        var results = [];
        for (var i = 0; i < this.length; i++) {
          var v = fn.call(this[i], i, this[i]);
          if (v !== null && v !== undefined) {
            if (Array.isArray(v)) {
              for (var j = 0; j < v.length; j++) results.push(v[j]);
            } else {
              results.push(v);
            }
          }
        }
        return {
          length: results.length,
          get: function(idx) {
            if (idx === undefined) return results.slice();
            var n = Number(idx);
            var pos = n < 0 ? results.length + n : n;
            return results[pos];
          },
          toArray: function() { return results.slice(); },
          each: function(cb) {
            for (var k = 0; k < results.length; k++) {
              if (cb.call(results[k], k, results[k]) === false) break;
            }
            return this;
          },
        };
      },
      text: function(val) {
        if (arguments.length > 0) {
          domCall({ op: 'setText', ids: this._ids, value: String(val) });
          return this;
        }
        return domCall({ op: 'text', ids: this._ids }).text || '';
      },
      html: function(val) {
        if (arguments.length > 0) {
          domCall({ op: 'setHtml', ids: this._ids, html: String(val) });
          return this;
        }
        var res = domCall({ op: 'html', ids: this._ids });
        return res.found ? res.text : null;
      },
      attr: function(name, val) {
        if (arguments.length === 0) {
          return domCall({ op: 'allAttrs', ids: this._ids }).attrs || {};
        }
        if (arguments.length >= 2) {
          domCall({ op: 'setAttr', ids: this._ids, name: String(name), value: val == null ? null : String(val) });
          return this;
        }
        var res = domCall({ op: 'attr', ids: this._ids, name: String(name) });
        return res.found ? res.text : undefined;
      },
      removeAttr: function(name) {
        domCall({ op: 'removeAttr', ids: this._ids, name: String(name) });
        return this;
      },
      prop: function(name) {
        if (name === 'tagName' || name === 'nodeName') {
          return this.length > 0 ? this[0].tagName.toUpperCase() : undefined;
        }
        if (name === 'outerHTML') {
          return domCall({ op: 'outerHtml', docId: this._docId, ids: this._ids }).text || '';
        }
        if (name === 'innerHTML') {
          return this.html();
        }
        return this.attr(name);
      },
      data: function(name) {
        if (arguments.length === 0) {
          var all = this.attr();
          var out = {};
          var keys = Object.keys(all);
          for (var i = 0; i < keys.length; i++) {
            if (keys[i].indexOf('data-') === 0) {
              var camel = keys[i].slice(5).replace(/-([a-z])/g, function(_, c) { return c.toUpperCase(); });
              out[camel] = all[keys[i]];
            }
          }
          return out;
        }
        var dashed = String(name).replace(/([A-Z])/g, '-$1').toLowerCase();
        return this.attr('data-' + dashed);
      },
      val: function() {
        return this.attr('value') || this.text();
      },
      hasClass: function(cls) {
        return !!domCall({ op: 'hasClass', ids: this._ids, name: String(cls) }).bool;
      },
      addClass: function(cls) {
        domCall({ op: 'addClass', ids: this._ids, name: String(cls) });
        return this;
      },
      removeClass: function(cls) {
        domCall({ op: 'removeClass', ids: this._ids, name: cls ? String(cls) : null });
        return this;
      },
      is: function(selector) {
        return !!domCall({ op: 'is', ids: this._ids, selector: String(selector) }).bool;
      },
      index: function() {
        return domCall({ op: 'index', ids: this._ids }).intVal;
      },
      remove: function(selector) {
        domCall({ op: 'remove', ids: this._ids, selector: selector ? String(selector) : null });
        return this;
      },
      empty: function() {
        domCall({ op: 'empty', ids: this._ids });
        return this;
      },
      append: function(content) {
        domCall({ op: 'append', ids: this._ids, html: typeof content === 'string' ? content : $.html(content) });
        return this;
      },
      prepend: function(content) {
        domCall({ op: 'prepend', ids: this._ids, html: typeof content === 'string' ? content : $.html(content) });
        return this;
      },
      after: function(content) {
        domCall({ op: 'after', ids: this._ids, html: typeof content === 'string' ? content : $.html(content) });
        return this;
      },
      before: function(content) {
        domCall({ op: 'before', ids: this._ids, html: typeof content === 'string' ? content : $.html(content) });
        return this;
      },
      replaceWith: function(content) {
        domCall({ op: 'replaceWith', ids: this._ids, html: typeof content === 'string' ? content : $.html(content) });
        return this;
      },
      clone: function() {
        return wrapIds(domCall({ op: 'clone', ids: this._ids }).ids);
      },
    };
    CheerioProto[Symbol.iterator] = function() {
      var idx = 0;
      var self = this;
      return {
        next: function() {
          if (idx < self.length) return { value: self[idx++], done: false };
          return { value: undefined, done: true };
        },
      };
    };

    function $(selector, context) {
      if (!selector) return wrapIds([]);
      if (selector._ids && selector._docId === docId) return selector;
      if (typeof selector === 'object' && typeof selector.__jsoupId === 'number') {
        return wrapIds([selector.__jsoupId]);
      }
      if (Array.isArray(selector)) {
        var ids = selector
          .map(function(item) { return item && typeof item.__jsoupId === 'number' ? item.__jsoupId : null; })
          .filter(function(id) { return id !== null; });
        return wrapIds(ids);
      }
      var selStr = String(selector).trim();
      if (selStr.charAt(0) === '<' && selStr.charAt(selStr.length - 1) === '>') {
        return wrapIds(domCall({ op: 'parseFragment', docId: docId, html: selStr }).ids);
      }
      var contextIds = [];
      if (context) {
        var wrappedCtx = $(context);
        contextIds = wrappedCtx._ids || [];
      }
      return wrapIds(domCall({ op: 'select', docId: docId, selector: selStr, ids: contextIds }).ids);
    }

    $.html = function(el) {
      if (el === undefined || el === null) {
        return domCall({ op: 'outerHtml', docId: docId, ids: [] }).text || '';
      }
      var wrapped = $(el);
      return domCall({ op: 'outerHtml', docId: docId, ids: wrapped._ids }).text || '';
    };
    $.xml = function(el) { return $.html(el); };
    $.text = function(el) {
      if (el === undefined || el === null) {
        return domCall({ op: 'text', ids: [docId] }).text || '';
      }
      return $(el).text();
    };
    $.root = function() {
      return wrapIds(domCall({ op: 'root', docId: docId }).ids);
    };

    return $;
  }

  // --- Streaming htmlparser2.Parser backed by Jsoup entity decoding ---
  var VOID_TAGS = {
    area: 1, base: 1, br: 1, col: 1, embed: 1, hr: 1, img: 1, input: 1,
    link: 1, meta: 1, param: 1, source: 1, track: 1, wbr: 1,
  };

  function decodeEntities(text, shouldDecode) {
    if (!shouldDecode || !text || text.indexOf('&') === -1) return text;
    return __native_unescape(text);
  }

  function parseTagAttributes(raw, lowerNames, shouldDecode) {
    var attribs = {};
    var attrRegex = /([^\s=/>"'`]+)(?:\s*=\s*(?:"([^"]*)"|'([^']*)'|([^\s"'=<>`]+)))?/g;
    var m;
    while ((m = attrRegex.exec(raw)) !== null) {
      var name = lowerNames ? m[1].toLowerCase() : m[1];
      var val = m[2] !== undefined ? m[2] : (m[3] !== undefined ? m[3] : (m[4] !== undefined ? m[4] : ''));
      attribs[name] = decodeEntities(val, shouldDecode);
    }
    return attribs;
  }

  function HtmlParser2(handler, options) {
    this._handler = handler || {};
    this._options = options || {};
    this._lowerTags = this._options.lowerCaseTags !== false;
    this._lowerAttrs = this._options.lowerCaseAttributeNames !== false;
    this._decodeEntities = this._options.decodeEntities !== false;
    this._xmlMode = !!this._options.xmlMode;
    this._buffer = '';
    this._paused = false;
    this._stack = [];
    this._rawTag = null;
  }

  HtmlParser2.prototype.pause = function() { this._paused = true; };
  HtmlParser2.prototype.resume = function() {
    this._paused = false;
    this._process(false);
  };
  HtmlParser2.prototype.reset = function() {
    this._buffer = '';
    this._paused = false;
    this._stack = [];
    this._rawTag = null;
    if (typeof this._handler.onreset === 'function') this._handler.onreset();
  };
  HtmlParser2.prototype.write = function(chunk) {
    if (chunk !== undefined && chunk !== null) {
      this._buffer += String(chunk);
    }
    if (!this._paused) this._process(false);
  };
  HtmlParser2.prototype.end = function(chunk) {
    if (chunk !== undefined && chunk !== null) {
      this._buffer += String(chunk);
    }
    this._paused = false;
    this._process(true);
    while (this._stack.length > 0) {
      var openTag = this._stack.pop();
      if (typeof this._handler.onclosetag === 'function') {
        this._handler.onclosetag(openTag, true);
      }
    }
    if (typeof this._handler.onend === 'function') this._handler.onend();
  };
  HtmlParser2.prototype.parseComplete = function(data) {
    this.reset();
    this.end(data);
  };

  HtmlParser2.prototype._process = function(isEnd) {
    var h = this._handler;
    var buf = this._buffer;
    var pos = 0;
    var len = buf.length;

    while (pos < len && !this._paused) {
      // Raw text mode for <script> and <style>
      if (this._rawTag) {
        var closeNeedle = '</' + this._rawTag;
        var closeIdx = buf.toLowerCase().indexOf(closeNeedle, pos);
        if (closeIdx === -1) {
          if (isEnd) {
            var rest = buf.slice(pos);
            if (rest && typeof h.ontext === 'function') h.ontext(rest);
            pos = len;
          }
          break;
        }
        var closeEnd = buf.indexOf('>', closeIdx);
        if (closeEnd === -1) {
          if (isEnd) pos = len;
          break;
        }
        if (closeIdx > pos && typeof h.ontext === 'function') {
          h.ontext(buf.slice(pos, closeIdx));
        }
        var endedRaw = this._rawTag;
        this._rawTag = null;
        if (this._stack.length && this._stack[this._stack.length - 1] === endedRaw) {
          this._stack.pop();
        }
        if (typeof h.onclosetag === 'function') h.onclosetag(endedRaw, false);
        pos = closeEnd + 1;
        continue;
      }

      var lt = buf.indexOf('<', pos);
      if (lt === -1) {
        var trailingText = buf.slice(pos);
        if (trailingText && typeof h.ontext === 'function') {
          h.ontext(decodeEntities(trailingText, this._decodeEntities));
        }
        pos = len;
        break;
      }

      if (lt > pos) {
        var textChunk = buf.slice(pos, lt);
        if (typeof h.ontext === 'function') {
          h.ontext(decodeEntities(textChunk, this._decodeEntities));
        }
        pos = lt;
        if (this._paused) break;
      }

      // Comment <!-- ... -->
      if (buf.startsWith('<!--', pos)) {
        var commentEnd = buf.indexOf('-->', pos + 4);
        if (commentEnd === -1) {
          if (isEnd) pos = len;
          break;
        }
        if (typeof h.oncomment === 'function') h.oncomment(buf.slice(pos + 4, commentEnd));
        pos = commentEnd + 3;
        continue;
      }

      // CDATA <![CDATA[ ... ]]>
      if (buf.startsWith('<![CDATA[', pos)) {
        var cdataEnd = buf.indexOf(']]>', pos + 9);
        if (cdataEnd === -1) {
          if (isEnd) pos = len;
          break;
        }
        if (typeof h.ontext === 'function') h.ontext(buf.slice(pos + 9, cdataEnd));
        pos = cdataEnd + 3;
        continue;
      }

      // Doctype / Processing instruction
      if (buf.charAt(pos + 1) === '!' || buf.charAt(pos + 1) === '?') {
        var piEnd = buf.indexOf('>', pos + 2);
        if (piEnd === -1) {
          if (isEnd) pos = len;
          break;
        }
        if (typeof h.onprocessinginstruction === 'function') {
          var innerPi = buf.slice(pos + 1, piEnd);
          var piName = innerPi.split(/\s+/)[0];
          h.onprocessinginstruction(piName, innerPi);
        }
        pos = piEnd + 1;
        continue;
      }

      // Find matching '>' respecting quotes inside tag attributes
      var gt = -1;
      var quote = '';
      for (var i = pos + 1; i < len; i++) {
        var ch = buf.charAt(i);
        if (quote) {
          if (ch === quote) quote = '';
        } else if (ch === '"' || ch === "'") {
          quote = ch;
        } else if (ch === '>') {
          gt = i;
          break;
        }
      }
      if (gt === -1) {
        if (isEnd) {
          if (typeof h.ontext === 'function') {
            h.ontext(decodeEntities(buf.slice(pos), this._decodeEntities));
          }
          pos = len;
        }
        break;
      }

      var rawTagContent = buf.slice(pos + 1, gt).trim();
      pos = gt + 1;

      // Closing tag </tag>
      if (rawTagContent.charAt(0) === '/') {
        var closeNameRaw = rawTagContent.slice(1).trim().split(/\s+/)[0] || '';
        var closeName = this._lowerTags ? closeNameRaw.toLowerCase() : closeNameRaw;
        if (!closeName) continue;
        var foundAt = this._stack.lastIndexOf(closeName);
        if (foundAt !== -1) {
          while (this._stack.length - 1 > foundAt) {
            var implied = this._stack.pop();
            if (typeof h.onclosetag === 'function') h.onclosetag(implied, true);
          }
          this._stack.pop();
          if (typeof h.onclosetag === 'function') h.onclosetag(closeName, false);
        } else {
          if (typeof h.onclosetag === 'function') h.onclosetag(closeName, false);
        }
        continue;
      }

      // Opening tag <tag ...>
      var selfClosing = rawTagContent.charAt(rawTagContent.length - 1) === '/';
      if (selfClosing) {
        rawTagContent = rawTagContent.slice(0, -1).trim();
      }
      var spaceIdx = rawTagContent.search(/\s/);
      var tagNameRaw = spaceIdx === -1 ? rawTagContent : rawTagContent.slice(0, spaceIdx);
      if (!tagNameRaw || !/^[A-Za-z]/.test(tagNameRaw)) {
        if (typeof h.ontext === 'function') {
          h.ontext('<' + rawTagContent + '>');
        }
        continue;
      }
      var tagName = this._lowerTags ? tagNameRaw.toLowerCase() : tagNameRaw;
      var attrRaw = spaceIdx === -1 ? '' : rawTagContent.slice(spaceIdx + 1);
      var attribs = attrRaw ? parseTagAttributes(attrRaw, this._lowerAttrs, this._decodeEntities) : {};

      if (typeof h.onopentagname === 'function') h.onopentagname(tagName);
      if (typeof h.onattribute === 'function') {
        var attrKeys = Object.keys(attribs);
        for (var ak = 0; ak < attrKeys.length; ak++) {
          h.onattribute(attrKeys[ak], attribs[attrKeys[ak]]);
        }
      }
      if (typeof h.onopentag === 'function') h.onopentag(tagName, attribs);

      var isVoid = !this._xmlMode && !!VOID_TAGS[tagName.toLowerCase()];
      if (selfClosing || isVoid) {
        if (typeof h.onclosetag === 'function') h.onclosetag(tagName, true);
      } else {
        this._stack.push(tagName);
        if (!this._xmlMode && (tagName.toLowerCase() === 'script' || tagName.toLowerCase() === 'style')) {
          this._rawTag = tagName.toLowerCase();
        }
      }
    }

    this._buffer = pos >= len ? '' : buf.slice(pos);
  };

  // --- Module registry for require(...) ---
  var storageModules = {
    storage: createStorageScope('storage'),
    localStorage: createStorageScope('local'),
    sessionStorage: createStorageScope('session'),
  };

  var modules = {
    'cheerio': { load: cheerioLoad, default: { load: cheerioLoad } },
    'htmlparser2': { Parser: HtmlParser2 },
    '@libs/fetch': { fetchApi: fetchApi, fetchText: fetchText, fetchProto: fetchProto },
    '@libs/novelStatus': { NovelStatus: NovelStatus },
    '@libs/filterInputs': { FilterTypes: FilterTypes },
    '@libs/pluginError': {
      PluginError: PluginError,
      createPluginError: createPluginError,
      httpError: httpError,
      checkResponse: checkResponse,
      isChallengeHtml: isChallengeHtml,
      assertNoChallenge: assertNoChallenge,
      isPluginError: isPluginError,
    },
    '@libs/isAbsoluteUrl': { isUrlAbsolute: isUrlAbsolute },
    '@libs/defaultCover': { defaultCover: '' },
    '@libs/storage': storageModules,
    'urlencode': { encode: urlencodeEncode, decode: urlencodeDecode },
    'dayjs': dayjs,
  };

  function customRequire(name) {
    if (Object.prototype.hasOwnProperty.call(modules, name)) {
      return modules[name];
    }
    throw new Error('Unsupported plugin module: ' + name);
  }

  // --- Plugin lifecycle & structured JSON invocation ---
  global.__plugin = null;

  global.__loadPlugin = function(rawCode) {
    var moduleObj = { exports: {} };
    var exportsObj = moduleObj.exports;
    var loader = new Function('require', 'module', 'exports', rawCode + '\n;return module.exports.default || exports.default || module.exports;');
    var instance = loader(customRequire, moduleObj, exportsObj);
    if (!instance || typeof instance !== 'object') {
      throw new Error('Plugin script did not export a valid plugin instance.');
    }
    global.__plugin = instance;
    return JSON.stringify({
      id: String(instance.id || ''),
      name: String(instance.name || ''),
      site: String(instance.site || ''),
      version: String(instance.version || '0.0.0'),
      icon: String(instance.icon || ''),
      hasParsePage: typeof instance.parsePage === 'function',
      hasFilters: !!(instance.filters && typeof instance.filters === 'object' && Object.keys(instance.filters).length > 0),
    });
  };

  function wrapError(err) {
    var msg = (err && err.message)
      ? String(err.message)
      : (err === null || err === undefined ? 'Plugin execution failed' : String(err));
    return JSON.stringify({
      __error: true,
      message: msg,
      stack: (err && err.stack) ? String(err.stack) : null,
      code: (err && err.code) ? String(err.code) : null,
      status: (err && typeof err.status === 'number') ? err.status : null,
      url: (err && err.url) ? String(err.url) : null,
    });
  }

  function cloneFilterValue(val, depth) {
    if (depth > 8 || val === null || val === undefined) return val;
    if (Array.isArray(val)) {
      var arr = [];
      for (var i = 0; i < val.length; i++) {
        arr.push(cloneFilterValue(val[i], depth + 1));
      }
      return arr;
    }
    if (typeof val === 'object') {
      var out = {};
      var keys = Object.keys(val);
      for (var k = 0; k < keys.length; k++) {
        var key = keys[k];
        if (typeof val[key] !== 'function') {
          out[key] = cloneFilterValue(val[key], depth + 1);
        }
      }
      return out;
    }
    return val;
  }

  function buildPopularFilters(pluginFilters, filtersJson) {
    var base = (pluginFilters && typeof pluginFilters === 'object')
      ? cloneFilterValue(pluginFilters, 0)
      : {};
    if (filtersJson) {
      var overrides = JSON.parse(filtersJson);
      if (overrides && typeof overrides === 'object') {
        var keys = Object.keys(overrides);
        for (var i = 0; i < keys.length; i++) {
          var key = keys[i];
          var nextVal = overrides[key];
          var prevVal = base[key];
          if (
            prevVal && typeof prevVal === 'object' && !Array.isArray(prevVal) &&
            nextVal && typeof nextVal === 'object' && !Array.isArray(nextVal)
          ) {
            var merged = cloneFilterValue(prevVal, 0);
            var subKeys = Object.keys(nextVal);
            for (var j = 0; j < subKeys.length; j++) {
              merged[subKeys[j]] = cloneFilterValue(nextVal[subKeys[j]], 0);
            }
            base[key] = merged;
          } else {
            base[key] = cloneFilterValue(nextVal, 0);
          }
        }
      }
    }
    return base;
  }

  global.__getFilters = function() {
    try {
      var rawFilters = (global.__plugin && global.__plugin.filters && typeof global.__plugin.filters === 'object')
        ? cloneFilterValue(global.__plugin.filters, 0)
        : {};
      return JSON.stringify({ __ok: true, data: rawFilters });
    } catch (err) {
      return wrapError(err);
    }
  };

  function normalizeCatalogPage(result) {
    if (Array.isArray(result)) {
      return { items: result, hasMorePages: null, totalPages: null };
    }
    if (result && typeof result === 'object') {
      var items = Array.isArray(result.novels)
        ? result.novels
        : (Array.isArray(result.items) ? result.items : []);
      var hasMore = null;
      if (typeof result.hasNextPage === 'boolean') {
        hasMore = result.hasNextPage;
      } else if (typeof result.hasMorePages === 'boolean') {
        hasMore = result.hasMorePages;
      } else if (typeof result.hasMore === 'boolean') {
        hasMore = result.hasMore;
      }
      var totalPages = (typeof result.totalPages === 'number' && isFinite(result.totalPages))
        ? Math.floor(result.totalPages)
        : null;
      return { items: items, hasMorePages: hasMore, totalPages: totalPages };
    }
    return { items: [], hasMorePages: false, totalPages: null };
  }

  global.__invokePopular = async function(pageNo, showLatest, filtersJson) {
    try {
      var opts = {
        showLatestNovels: !!showLatest,
        filters: buildPopularFilters(global.__plugin && global.__plugin.filters, filtersJson),
      };
      var result = await global.__plugin.popularNovels(pageNo, opts);
      return JSON.stringify({ __ok: true, data: normalizeCatalogPage(result).items });
    } catch (err) {
      return wrapError(err);
    }
  };

  global.__invokePopularPage = async function(pageNo, showLatest, filtersJson) {
    try {
      var opts = {
        showLatestNovels: !!showLatest,
        filters: buildPopularFilters(global.__plugin && global.__plugin.filters, filtersJson),
      };
      var result = await global.__plugin.popularNovels(pageNo, opts);
      return JSON.stringify({ __ok: true, data: normalizeCatalogPage(result) });
    } catch (err) {
      return wrapError(err);
    }
  };

  global.__invokeSearch = async function(searchTerm, pageNo) {
    try {
      var result = await global.__plugin.searchNovels(String(searchTerm), pageNo);
      return JSON.stringify({ __ok: true, data: normalizeCatalogPage(result).items });
    } catch (err) {
      return wrapError(err);
    }
  };

  global.__invokeSearchPage = async function(searchTerm, pageNo) {
    try {
      var result = await global.__plugin.searchNovels(String(searchTerm), pageNo);
      return JSON.stringify({ __ok: true, data: normalizeCatalogPage(result) });
    } catch (err) {
      return wrapError(err);
    }
  };

  global.__invokeParseNovel = async function(novelPath) {
    try {
      var result = await global.__plugin.parseNovel(String(novelPath));
      return JSON.stringify({ __ok: true, data: result || {} });
    } catch (err) {
      return wrapError(err);
    }
  };

  global.__invokeParsePage = async function(novelPath, page) {
    try {
      if (typeof global.__plugin.parsePage !== 'function') {
        throw new Error('Plugin does not implement parsePage.');
      }
      var result = await global.__plugin.parsePage(String(novelPath), String(page));
      return JSON.stringify({ __ok: true, data: result || { chapters: [] } });
    } catch (err) {
      return wrapError(err);
    }
  };

  global.__invokeParseChapter = async function(chapterPath) {
    try {
      var result = await global.__plugin.parseChapter(String(chapterPath));
      return JSON.stringify({ __ok: true, data: result == null ? '' : String(result) });
    } catch (err) {
      return wrapError(err);
    }
  };

  global.__invokeResolveUrl = function(path, isNovel) {
    try {
      if (typeof global.__plugin.resolveUrl === 'function') {
        var resolved = global.__plugin.resolveUrl(String(path), !!isNovel);
        return JSON.stringify({ __ok: true, data: String(resolved || '') });
      }
      var rawPath = String(path || '');
      if (isUrlAbsolute(rawPath)) {
        return JSON.stringify({ __ok: true, data: rawPath });
      }
      var site = String(global.__plugin.site || '').replace(/\/+$/, '');
      var cleanPath = rawPath.replace(/^\/+/, '');
      return JSON.stringify({ __ok: true, data: site ? (site + '/' + cleanPath) : rawPath });
    } catch (err) {
      return wrapError(err);
    }
  };
})(globalThis);
