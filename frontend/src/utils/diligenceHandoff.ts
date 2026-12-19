import type { SecurityType } from '../models/deal';

// Each instrument's phrases. A phrase is removed once matched, so "Simple Agreement for
// Future Equity" counts only as a SAFE and "Revenue Sharing Note" only as revenue share.
const INSTRUMENTS: ReadonlyArray<readonly [SecurityType, RegExp]> = [
  ['SAFE', /\b(?:crowd\s+)?safes?\b|\bsimple\s+agreements?\s+for\s+future\s+equity\b/gi],
  ['REVENUE_SHARE', /\brevenue[\s-]+shar(?:e|ing)(?:\s+(?:notes?|agreements?))?\b/gi],
  ['NOTE', /\b(?:convertible\s+)?(?:promissory\s+)?notes?\b|\bdebt\b/gi],
  ['EQUITY', /\b(?:(?:non-?voting|voting)\s+)?(?:common|preferred)\s+(?:stock|equity|shares?)\b|\bequity\b|\b(?:stock|shares)\b/gi],
  ['OTHER', /\btoken(?:s|ized)?\b|\bdigital\s+securit(?:y|ies)\b/gi],
];

/**
 * Maps a security label to a deal security type. Canonical labels map exactly. Free text
 * (some platform adapters store it unnormalized) maps only when it names exactly one
 * instrument; anything ambiguous or unrecognised stays UNKNOWN for the user to choose.
 */
export function diligenceSecurityType(value: string | null): SecurityType {
  const text = value?.replace(/\s+/g, ' ').trim() ?? '';
  if (!text || /^other$/i.test(text)) return 'UNKNOWN';
  if (/\b(?:senior|subordinate|junior)\s+to\b/i.test(text)) return 'UNKNOWN';
  const found = new Set<SecurityType>();
  // "Equity crowdfunding" names the exemption, not an instrument.
  let rest = text.replace(/\bequity\s+crowdfunding\b/gi, ' ');
  for (const [type, pattern] of INSTRUMENTS) {
    rest = rest.replace(pattern, () => {
      found.add(type);
      return ' ';
    });
  }
  return found.size === 1 ? [...found][0] : 'UNKNOWN';
}
