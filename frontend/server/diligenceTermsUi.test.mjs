import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
import test from 'node:test';
import ts from 'typescript';

test('diligence handoff maps exact security subtypes without guessing ambiguous instruments', async () => {
  const source = await readFile(new URL('../src/utils/diligenceHandoff.ts', import.meta.url), 'utf8');
  const javascript = ts.transpileModule(source, { compilerOptions: { module: ts.ModuleKind.ES2022 } }).outputText;
  const { diligenceSecurityType } = await import(`data:text/javascript;base64,${Buffer.from(javascript).toString('base64')}`);
  assert.equal(diligenceSecurityType('SAFE'), 'SAFE');
  assert.equal(diligenceSecurityType('Convertible Note'), 'NOTE');
  assert.equal(diligenceSecurityType('Revenue Share'), 'REVENUE_SHARE');
  assert.equal(diligenceSecurityType('Preferred Stock'), 'EQUITY');
  assert.equal(diligenceSecurityType('SAFE and Convertible Note'), 'UNKNOWN');
  assert.equal(diligenceSecurityType(null), 'UNKNOWN');
});

test('offering prefill maps unnormalized platform security text only when it names one instrument', async () => {
  const source = await readFile(new URL('../src/utils/diligenceHandoff.ts', import.meta.url), 'utf8');
  const javascript = ts.transpileModule(source, { compilerOptions: { module: ts.ModuleKind.ES2022 } }).outputText;
  const { diligenceSecurityType } = await import(`data:text/javascript;base64,${Buffer.from(javascript).toString('base64')}`);
  const expected = {
    // Canonical labels written by OfferingTermNormalizer and SEC Form C categories.
    'SAFE': 'SAFE', 'Common Stock': 'EQUITY', 'Preferred Stock': 'EQUITY', 'Convertible Note': 'NOTE',
    'Revenue Share': 'REVENUE_SHARE', 'Token': 'OTHER', 'Debt': 'NOTE', 'Equity': 'EQUITY', 'Other': 'UNKNOWN',
    // Raw text a platform adapter can store without normalization.
    'Convertible Notes': 'NOTE', 'Convertible Promissory Note': 'NOTE', 'Crowd SAFE': 'SAFE',
    'Simple Agreement for Future Equity': 'SAFE', 'Non-Voting Common Stock': 'EQUITY',
    'Preferred Equity': 'EQUITY', 'Revenue Sharing Note': 'REVENUE_SHARE', 'Security Token': 'OTHER',
    'Stock': 'EQUITY', 'Common Shares': 'EQUITY', 'Tokens': 'OTHER',
    // Ambiguous or unrecognised text is left for the user.
    'SAFE and Convertible Note': 'UNKNOWN', 'Common Stock and Convertible Notes': 'UNKNOWN',
    'Note senior to a SAFE': 'UNKNOWN', 'Equity Crowdfunding': 'UNKNOWN', 'Units': 'UNKNOWN', 'Membership Interests': 'UNKNOWN', '': 'UNKNOWN',
  };
  for (const [label, type] of Object.entries(expected)) assert.equal(diligenceSecurityType(label), type, label);
});

test('packet shows term meaning, original excerpts and campaign verification independently', async () => {
  const page = await readFile(new URL('../src/pages/diligenceDetailPage.ts', import.meta.url), 'utf8');
  assert.match(page, /source\.semanticType/);
  assert.match(page, /source\.accession/);
  assert.match(page, /escapeHtml\(item\.rawExcerpt\)/);
  assert.match(page, /intermediary identity does not prove campaign availability/);
  assert.match(page, /Multiple filed terms/);
  assert.doesNotMatch(page, /createDeal\(/);
});
