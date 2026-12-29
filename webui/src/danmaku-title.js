'use strict';

// 移植自安卓端 api/danmaku/DanmakuTitleParser.java 与 api/DanmakuMatcher.java：
// 标题/文件名清洗、季集解析、标题替换、作品相似度与集数匹配。
const { t2s } = require('./danmaku-trans');

const DEFAULT_TITLE_REPLACE = '[{"rules":[{"^〔(.-)〕":"%1"},{"^.*《(.-)》":"%1"}]}]';

const FORMAT_SXXE = /^(.*?)\s*[sS](\d+)[eE](\d+)/;
const FORMAT_E = /^(.*?)\s*[eE](\d+)/;
const SPLIT_NUMBERS = /([^\d]*)(\d+)([^\d]*)/g;

function cleanName(name) {
  if (!name) return '';
  let value = String(name);
  value = value.replace(/^\[.*?\]/, ' ');
  value = value.replace(/^\(.*?\)/, ' ');
  value = value.replace(/[_.\[\]]/g, ' ');
  value = value.replace(/第\s*\d+\s*季/g, '');
  value = value.replace(/第\s*\d+\s*部/g, '');
  value = value.replace(/第[一二三四五六七八九十]+季/g, '');
  value = value.replace(/第[一二三四五六七八九十]+部/g, '');
  value = value.trim();
  value = value.replace(/[!@#.?+\-%&*_=,/~`]+$/, '');
  return value.trim();
}

function stripVariant(episode) {
  return episode == null ? '' : String(episode).replace(/v\d+$/, '');
}

function chineseToNumber(chinese) {
  if (!chinese) return 0;
  if (/^\d+$/.test(chinese)) return parseInt(chinese, 10) || 0;
  let total = 0;
  let number = 0;
  let ten = false;
  for (const c of String(chinese)) {
    if (c === '十') {
      number = number === 0 ? 1 : number;
      total += number * 10;
      number = 0;
      ten = true;
    } else if (c === '两') {
      number = 2;
    } else {
      const digit = '零一二三四五六七八九'.indexOf(c);
      if (digit >= 0) number = digit;
    }
  }
  if (number > 0 || (!ten && total === 0)) total += number;
  return total > 0 ? total : number;
}

function numberToChinese(number) {
  const n = Number(number) || 0;
  if (n === 0) return '零';
  const numerals = ['零', '一', '二', '三', '四', '五', '六', '七', '八', '九'];
  const units = ['', '十', '百', '千'];
  const bigUnits = ['', '万', '亿'];
  const digits = String(n);
  let result = '';
  let pendingZero = false;
  const length = digits.length;
  for (let i = 0; i < length; i++) {
    const digit = digits.charCodeAt(i) - 48;
    const position = length - i;
    const smallIndex = ((position - 1) % 4) + 1;
    const smallUnit = units[smallIndex - 1];
    if (digit === 0) {
      pendingZero = true;
    } else {
      if (pendingZero) { result += '零'; pendingZero = false; }
      if (digit === 1 && smallIndex === 2 && i === 0) result += smallUnit;
      else result += numerals[digit] + smallUnit;
    }
    if (position % 4 === 1 && position > 1) {
      const bigIndex = (position - 1) / 4;
      if (bigIndex < bigUnits.length) result += bigUnits[bigIndex];
    }
  }
  const value = result.replace(/零+$/, '');
  return value || '零';
}

function formatDated(m, title) {
  let out = title;
  const subtitle = m[3] ? String(m[3]).replace(/\./g, ' ').trim() : '';
  if (subtitle) out += ': ' + subtitle;
  return out + ' (' + m[2] + ')';
}

// 与 DanmakuTitleParser.java 的 21 条 guess.lua 规则保持一致（顺序敏感）。
const RULES = [
  [/^(.*?)\s*[_\-\s]\s*第\s*(\d+)\s*[季部]+\s*[_\-\s]\s*第\s*(\d+[.v]?\d*)\s*[话集回]/, (m) => `${cleanName(m[1])} S${m[2]}E${stripVariant(m[3])}`],
  [/^(.*?)\s*[_\-\s]\s*第([一二三四五六七八九十]+)[季部]+\s*[_\-\s]\s*第\s*(\d+[.v]?\d*)\s*[话集回]/, (m) => `${cleanName(m[1])} S${chineseToNumber(m[2])}E${stripVariant(m[3])}`],
  [/^(.*?)\s*[_\-\s]\s*第\s*(\d+)\s*[季部]+\s*[_\-\s]\s*[^\ddD][eEpP]+(\d+[.v]?\d*)/, (m) => `${cleanName(m[1])} S${m[2]}E${stripVariant(m[3])}`],
  [/^(.*?)\s*[_\-\s]\s*第([一二三四五六七八九十]+)[季部]+\s*[_\-\s]\s*[^\ddD][eEpP]+(\d+[.v]?\d*)/, (m) => `${cleanName(m[1])} S${chineseToNumber(m[2])}E${stripVariant(m[3])}`],
  [/^(.*?)\s*[_\.\s]\s*(\d{4})[_.\s]\d\d[_.\s]\d\d\s*[_.\s]?(.*?)\s*[_.\s]\d+[pPkKxXbBfF]/, (m) => formatDated(m, cleanName(m[1]))],
  [/^(.*?)\s*[_\.\s]\s*(\d{4})\s*[_\.\s]\s*[sS](\d+)[.\-\s:]?[eE](\d+\.?\d*)/, (m) => `${cleanName(m[1])} (${m[2]}) S${m[3]}E${m[4]}`],
  [/^(.*?)\s*[_\.\s]\s*(\d{4})\s*[_\.\s]\s*[^\ddD][eEpP]+(\d+\.?\d*)/, (m) => `${cleanName(m[1])} (${m[2]}) E${m[3]}`],
  [/^(.*?)\s*[_\-\s]\s*[sS](\d+)[.\-\s:]?[eE](\d+[.v]?\d*)\s*[_\.\s]\s*(\d{4})[^\dhHxXvVpPkKbBfF]/, (m) => `${cleanName(m[1])} (${m[4]}) S${m[2]}E${stripVariant(m[3])}`],
  [/^(.*?)\s*[_\-\s]\s*[sS](\d+)[.\-\s:]?[eE](\d+\.?\d*)/, (m) => `${cleanName(m[1])} S${m[2]}E${m[3]}`],
  [/^(.*?)\s*[_\.\s]\s*(\d+)[nrdsth]+[_\.\s]\s*[sS]eason[_\.\s]\s*\[(\d+[.v]?\d*)\]/, (m) => `${cleanName(m[1])} S${m[2]}E${stripVariant(m[3])}`],
  [/^(.*?)\s*[^\ddD][eEpP]+(\d+[.v]?\d*)[_\.\s]\s*(\d{4})[^\dhHxXvVpPkKbBfF]/, (m) => `${cleanName(m[1])} (${m[3]}) E${stripVariant(m[2])}`],
  [/^(.*?)\s*[^\ddD][eEpP]+(\d+\.?\d*)/, (m) => `${cleanName(m[1])} E${m[2]}`],
  [/^(.*?)\s*第\s*(\d+[.v]?\d*)\s*[话集回]/, (m) => `${cleanName(m[1])} E${stripVariant(m[2])}`],
  [/^(.*?)\s*\[(\d+[.v]?\d*)\]/, (m) => `${cleanName(m[1])} E${stripVariant(m[2])}`],
  [/^(.*?)\s*\[(\d+[.v]?\d*)\(\w+\)\]/, (m) => `${cleanName(m[1])} E${stripVariant(m[2])}`],
  [/^(.*?)\s*[\-#]\s*(\d+\.?\d*)\s*/, (m) => `${cleanName(m[1])} E${m[2]}`],
  [/^(.*?)\s*[\[(]([OVADSPs]+)[\])]/, (m) => `${cleanName(m[1])} [${m[2]}]`],
  [/^(.*?)\s*[_\-\s]\s*(\d?\d)x(\d\d?\d?\d?)[^\dhHxXvVpPkKbBfF]/, (m) => `${cleanName(m[1])} S${m[2]}E${m[3]}`],
  [/^\((\d{4})\.?\d?\d?\.?\d?\d?\)\s*(.*?)\s*[\[(]/, (m) => `${cleanName(m[2])} (${m[1]})`],
  [/^(.*?)\s*[_\.\s]\s*(\d{4})[^\dhHxXvVpPkKbBfF]/, (m) => `${cleanName(m[1])} (${m[2]})`],
  [/^\[.*?\]\s*\[?(.*?)\]?\s*[\[(]/, (m) => cleanName(m[1])],
];

function formatFileName(fileName) {
  if (fileName == null) return null;
  const text = String(fileName).replace(/\u2009/g, ' ');
  for (const [pattern, handler] of RULES) {
    const m = pattern.exec(text);
    if (m) return handler(m);
  }
  return null;
}

function parseFormatted(formatted) {
  let m = FORMAT_SXXE.exec(formatted);
  if (m) return { name: m[1], season: parseInt(m[2], 10) || 0, episode: parseInt(m[3], 10) || 0 };
  m = FORMAT_E.exec(formatted);
  if (m) return { name: m[1], season: 0, episode: parseInt(m[2], 10) || 0 };
  return { name: formatted, season: 0, episode: 0 };
}

function parseFileName(fileNameNoExt) {
  if (!fileNameNoExt) return null;
  const formatted = formatFileName(String(fileNameNoExt).replace(/\u2009/g, ' '));
  if (formatted == null) return null;
  return parseFormatted(formatted);
}

function parseMediaTitle(mediaTitle) {
  if (!mediaTitle) return null;
  let value = String(mediaTitle).replace(/\u2009/g, ' ');
  const pipe = value.indexOf('|');
  if (pipe > 0) value = value.slice(0, pipe).trim();
  const formatted = formatFileName(value);
  if (formatted == null) return { name: value, season: 0, episode: 0 };
  return parseFormatted(formatted);
}

function episodeNumberFromParser(fileName) {
  if (!fileName) return null;
  const formatted = formatFileName(String(fileName).replace(/\u2009/g, ' '));
  if (formatted == null) return null;
  let m = FORMAT_SXXE.exec(formatted);
  if (m) return parseInt(m[3], 10) || 0;
  m = FORMAT_E.exec(formatted);
  return m ? (parseInt(m[2], 10) || 0) : null;
}

function splitByNumbers(value) {
  const parts = [];
  SPLIT_NUMBERS.lastIndex = 0;
  let m;
  while ((m = SPLIT_NUMBERS.exec(String(value || '')))) {
    parts.push({ pre: m[1] || '', number: parseInt(m[2], 10) || 0, post: m[3] || '' });
  }
  return parts;
}

function getSeriesEpisodes(reference, current) {
  if (reference == null || current == null) return null;
  const left = splitByNumbers(reference);
  const right = splitByNumbers(current);
  const leftTitle = formatFileName(reference);
  const rightTitle = formatFileName(current);
  if (leftTitle != null && rightTitle != null) {
    const lm = FORMAT_SXXE.exec(leftTitle);
    const rm = FORMAT_SXXE.exec(rightTitle);
    if (lm && rm && lm[2] !== rm[2]) return null;
  }
  const min = Math.min(left.length, right.length);
  for (let i = 0; i < min; i++) {
    const a = left[i];
    const b = right[i];
    if (a.pre !== b.pre) return null;
    if (a.number !== b.number) return [a.number, b.number];
    if (a.post !== b.post) return null;
  }
  return null;
}

function toRegex(pattern) {
  let value = String(pattern == null ? '' : pattern).replace(/%%/g, '\u0000');
  value = value
    .replace(/%d/g, '\\d')
    .replace(/%s/g, '\\s')
    .replace(/%w/g, '\\w')
    .replace(/%a/g, '[a-zA-Z]')
    .replace(/%-/g, '-')
    .replace(/%\./g, '\\.')
    .replace(/%\(/g, '\\(')
    .replace(/%\)/g, '\\)')
    .replace(/%\[/g, '\\[')
    .replace(/%\]/g, '\\]')
    .replace(/\.-/g, '.*?');
  return value.replace(/\u0000/g, '%');
}

function expandReplacement(replacement, match) {
  const text = replacement == null ? '' : String(replacement);
  let out = '';
  for (let i = 0; i < text.length; i++) {
    const c = text[i];
    if ((c === '%' || c === '$') && i + 1 < text.length && /\d/.test(text[i + 1])) {
      const group = Number(text[i + 1]);
      if (group >= 1 && group <= match.length - 1) {
        out += match[group] == null ? '' : match[group];
        i++;
        continue;
      }
    }
    out += c;
  }
  return out;
}

function replacePattern(value, pattern, replacement) {
  if (!pattern) return value;
  let regex;
  try { regex = new RegExp(pattern, 'g'); } catch (e) { return value; }
  return String(value).replace(regex, (...args) => expandReplacement(replacement, args));
}

function titleReplace(title, rulesJson) {
  if (title == null) return '';
  const raw = rulesJson == null || String(rulesJson).trim() === '' ? DEFAULT_TITLE_REPLACE : String(rulesJson);
  let parsed;
  try { parsed = JSON.parse(raw); } catch (e) { return String(title); }
  if (!Array.isArray(parsed)) return String(title);
  let result = String(title);
  for (const group of parsed) {
    if (!group || typeof group !== 'object' || !Array.isArray(group.rules)) continue;
    for (const entry of group.rules) {
      if (!entry || typeof entry !== 'object') continue;
      for (const [pattern, replacement] of Object.entries(entry)) {
        result = replacePattern(result, toRegex(pattern), replacement);
        result = result.replace(/[_.]/g, ' ').trim();
        result = result.replace(/[@#.+%\-&*=,/~`]+$/, '');
      }
    }
  }
  return result;
}

// ------------------------------------------------------------ matcher

const SEASON_EN = /(?<![a-z])season\s*(\d{1,2})/i;
const SEASON_CN = /第\s*([0-9一二三四五六七八九十两]+)\s*[季部]/;
const SEASON_SXX = /(?<![A-Za-z0-9])[sS](\d{1,2})(?![0-9])/;
const BRACKETS = /\[[^\]]*\]|【[^】]*】/g;
const PARENS = /\([^)]*\)|（[^）]*）/g;
const NON_KEY = /[^\p{L}\p{N}]+/gu;
const YEAR = /(?<![0-9])(?:19|20)\d{2}(?![0-9])/g;

const EP_SXXE = /[sS]\d{1,3}\s*[eE]\s*0*(\d{1,4})/i;
const EP_WORD = /(?<![a-z])(?:episode|ep|e)\s*0*(\d{1,4})/i;
const EP_CN = /第\s*0*(\d{1,4})\s*[集话回]/;
const EP_SUFFIX = /0*(\d{1,4})\s*[集话回]/;
const EP_LEADING = /^\s*0*(\d{1,3})\s*[.、,:：\-]/;
const EP_BARE = /^\s*0*(\d{1,3})\s*$/;

function keyOf(raw) {
  if (raw == null || raw === '') return '';
  return t2s(String(raw)).toLowerCase().replace(NON_KEY, '');
}

function firstInt(pattern, text) {
  const m = pattern.exec(text);
  if (!m) return null;
  const n = parseInt(m[1], 10);
  return Number.isFinite(n) ? n : 0;
}

function chineseNumber(value) {
  if (!value) return 0;
  if (/^\d+$/.test(value)) return parseInt(value, 10) || 0;
  let total = 0;
  let section = 0;
  let ten = false;
  for (const c of String(value)) {
    if (c === '十') {
      section = section === 0 ? 1 : section;
      total += section * 10;
      section = 0;
      ten = true;
    } else if (c === '两') {
      section = 2;
    } else {
      const digit = '零一二三四五六七八九'.indexOf(c);
      if (digit >= 0) section = digit;
    }
  }
  if (section > 0 || (!ten && total === 0)) total += section;
  return total;
}

function episodeNumber(text) {
  if (text == null || text === '') return null;
  const value = t2s(String(text));
  for (const pattern of [EP_SXXE, EP_WORD, EP_CN, EP_SUFFIX, EP_LEADING, EP_BARE]) {
    const n = firstInt(pattern, value);
    if (n != null) return n;
  }
  const parsed = episodeNumberFromParser(value);
  return parsed == null ? null : parsed;
}

function parseTitle(raw) {
  let text = raw == null ? '' : t2s(String(raw));
  let season = 0;
  let m = SEASON_EN.exec(text);
  if (m) {
    season = parseInt(m[1], 10) || 0;
    text = text.replace(new RegExp(SEASON_EN.source, 'gi'), ' ');
  }
  m = SEASON_CN.exec(text);
  if (m) {
    const value = chineseNumber(m[1]);
    if (value > 0) season = value;
    text = text.replace(new RegExp(SEASON_CN.source, 'g'), ' ');
  }
  if (season === 0) {
    m = SEASON_SXX.exec(text);
    if (m) {
      season = parseInt(m[1], 10) || 0;
      text = text.replace(new RegExp(SEASON_SXX.source, 'g'), ' ');
    }
  }
  text = text.replace(BRACKETS, ' ');
  text = text.replace(PARENS, ' ');
  const withoutYear = text.replace(YEAR, ' ');
  if (keyOf(withoutYear)) text = withoutYear;
  return { base: keyOf(text), season };
}

function titleFull(title) {
  return title.season > 1 ? `${title.base}第${title.season}季` : title.base;
}

function jaro(a, b) {
  const la = a.length;
  const lb = b.length;
  let window = Math.max(la, lb) / 2 - 1;
  if (window < 0) window = 0;
  window = Math.floor(window);
  const matchedA = new Array(la).fill(false);
  const matchedB = new Array(lb).fill(false);
  let matches = 0;
  for (let i = 0; i < la; i++) {
    const start = Math.max(0, i - window);
    const end = Math.min(lb, i + window + 1);
    for (let j = start; j < end; j++) {
      if (matchedB[j] || a[i] !== b[j]) continue;
      matchedA[i] = true;
      matchedB[j] = true;
      matches++;
      break;
    }
  }
  if (matches === 0) return 0;
  let transpositions = 0;
  let k = 0;
  for (let i = 0; i < la; i++) {
    if (!matchedA[i]) continue;
    while (k < lb && !matchedB[k]) k++;
    if (k < lb && a[i] !== b[k]) transpositions++;
    k++;
  }
  const half = transpositions / 2;
  return ((matches / la) + (matches / lb) + ((matches - half) / matches)) / 3;
}

function jaroWinkler(left, right) {
  if (!left.length && !right.length) return 1;
  if (!left.length || !right.length) return 0;
  const a = Array.from(left);
  const b = Array.from(right);
  const j = jaro(a, b);
  let prefix = 0;
  while (prefix < 4 && prefix < a.length && prefix < b.length && a[prefix] === b[prefix]) prefix++;
  return j + prefix * 0.1 * (1 - j);
}

function similarity(left, right) {
  if (!left || !right) return 0;
  if (left === right) return 1;
  const lengthRatio = Math.min(left.length, right.length) / Math.max(left.length, right.length);
  if (left.startsWith(right) || right.startsWith(left)) return 0.90 + 0.09 * lengthRatio;
  if (left.includes(right) || right.includes(left)) return Math.max(0.80, 0.72 + 0.18 * lengthRatio);
  return jaroWinkler(left, right);
}

function animeScore(queryRaw, candidateRaw) {
  const query = parseTitle(queryRaw);
  const candidate = parseTitle(candidateRaw);
  if (!query.base || !candidate.base) return 0;
  let score = similarity(query.base, candidate.base);
  if (query.season > 0 && candidate.season > 0) {
    if (query.season !== candidate.season) score -= 0.2;
  } else if (query.season > 1 && candidate.season === 0) {
    score -= 0.15;
  } else if (candidate.season > 1 && query.season === 0) {
    score -= 0.1;
  }
  if (query.season > 0 || candidate.season > 0) score = Math.max(score, jaroWinkler(titleFull(query), titleFull(candidate)));
  return Math.max(0, Math.min(1, score));
}

function pickEpisode(items, target) {
  if (!items || !items.length) return null;
  if (target == null) {
    return items.slice().sort((a, b) => (a.order || 0) - (b.order || 0))[0];
  }
  let nearest = null;
  let best = Infinity;
  for (const item of items) {
    const number = item.episodeNumber == null || item.episodeNumber === '' ? null : Number(item.episodeNumber);
    if (number == null || !Number.isFinite(number)) continue;
    if (number === target) return item;
    const diff = Math.abs(number - target);
    if (diff < best) {
      best = diff;
      nearest = item;
    }
  }
  if (nearest) return nearest;
  return items.slice().sort((a, b) => (a.order || 0) - (b.order || 0))[0];
}

function matchCatalog(catalog, name, target) {
  if (!catalog || !catalog.length) return null;
  if (name && String(name).trim()) {
    const groups = new Map();
    for (const item of catalog) {
      const order = item.order == null ? 0 : item.order;
      if (!groups.has(order)) groups.set(order, []);
      groups.get(order).push(item);
    }
    let best = null;
    let bestOrder = Number.MAX_SAFE_INTEGER;
    let bestScore = -1;
    for (const [order, group] of groups) {
      if (!group.length) continue;
      const title = group[0].animeTitle || '';
      const score = title ? animeScore(name, title) : 0;
      if (score > bestScore || (score === bestScore && order < bestOrder)) {
        bestScore = score;
        bestOrder = order;
        best = group;
      }
    }
    if (best && best.length) return pickEpisode(best, target);
  }
  return pickEpisode(catalog, target);
}

function isChinese(value) {
  return /[\u4e00-\u9fff]/.test(String(value == null ? '' : value));
}

function normalizeAutoTitle(title) {
  if (!title) return '';
  let value = String(title);
  value = value.replace(/<[^>]*>/g, '');
  value = value.replace(/\[[^\]]*\]/g, '');
  value = value.replace(/【[^】]*】/g, '');
  value = value.replace(/\([^)]*\)/g, '');
  value = value.replace(/（[^）]*）/g, '');
  value = value.replace(/\s+/g, '');
  value = value.replace(/[\p{P}\p{C}]/gu, '');
  return value.toLowerCase();
}

module.exports = {
  DEFAULT_TITLE_REPLACE,
  cleanName,
  formatFileName,
  parseFileName,
  parseMediaTitle,
  episodeNumber,
  getSeriesEpisodes,
  chineseToNumber,
  numberToChinese,
  titleReplace,
  parseTitle,
  animeScore,
  similarity,
  jaroWinkler,
  matchCatalog,
  pickEpisode,
  keyOf,
  isChinese,
  normalizeAutoTitle,
};
