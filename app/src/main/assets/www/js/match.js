// Is what you said (or typed) close enough to the line? Forgiving on purpose: the phone's speech
// recogniser drops small words and you may be half asleep.
const CONTRACTIONS = {
  im: 'i am', ive: 'i have', ill: 'i will', youre: 'you are', its: 'it is', cant: 'cannot',
  dont: 'do not', wont: 'will not', lets: 'let us', theyre: 'they are', were: 'we are', thats: 'that is',
};

export function norm(s) {
  return String(s || '')
    .toLowerCase()
    .replace(/[’'`]/g, '')
    .replace(/[^a-z0-9ऀ-ॿ]+/g, ' ')
    .trim()
    .split(/\s+/)
    .map((w) => CONTRACTIONS[w] || w)
    .join(' ')
    .replace(/\bcan not\b/g, 'cannot');
}

export function words(s) {
  return norm(s).split(' ').filter(Boolean);
}

function lev(a, b) {
  if (Math.abs(a.length - b.length) > 1) return 2;
  const d = Array.from({ length: a.length + 1 }, (_, i) => [i]);
  for (let j = 1; j <= b.length; j++) d[0][j] = j;
  for (let i = 1; i <= a.length; i++) {
    for (let j = 1; j <= b.length; j++) {
      d[i][j] = Math.min(d[i - 1][j] + 1, d[i][j - 1] + 1, d[i - 1][j - 1] + (a[i - 1] === b[j - 1] ? 0 : 1));
    }
  }
  return d[a.length][b.length];
}

function same(x, y) {
  if (x === y) return true;
  if (x.length >= 4 && y.length >= 4) return lev(x, y) <= 1 || x.slice(0, 5) === y.slice(0, 5);
  return false;
}

/** Share of the line's words that appear, in order, in what was heard (0..1). */
export function score(heard, target) {
  const a = words(heard);
  const b = words(target);
  if (!b.length) return 0;
  const dp = Array.from({ length: a.length + 1 }, () => new Array(b.length + 1).fill(0));
  for (let i = 1; i <= a.length; i++) {
    for (let j = 1; j <= b.length; j++) {
      dp[i][j] = same(a[i - 1], b[j - 1]) ? dp[i - 1][j - 1] + 1 : Math.max(dp[i - 1][j], dp[i][j - 1]);
    }
  }
  return dp[a.length][b.length] / b.length;
}

export const SAY_OK = 0.6;
export const TYPE_OK = 0.8;
