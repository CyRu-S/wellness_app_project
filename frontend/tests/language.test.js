import { loadModule } from './loadModule.js';
import test from 'node:test';
import assert from 'node:assert/strict';
import { translate, translations } from '../src/i18n/translations.js';

test('settings translations switch between English and Telugu script', () => {
  assert.equal(translate('en', 'language'), 'Language');
  assert.equal(translate('te', 'language'), 'భాష');
  assert.equal(translate('te', 'settings'), 'సెట్టింగులు');
  assert.equal(translate('te', 'todayMealPlan', { value: 42 }), 'ఈ రోజు భోజన ప్రణాళిక: 42% నమోదుైంది');
  assert.match(translations.te.signOutAdmin, /[\u0C00-\u0C7F]/);
});

test('missing Telugu entries fall back to English', () => {
  assert.equal(translate('te', 'unknown-key'), 'unknown-key');
  assert.equal(translate('invalid', 'language'), 'Language');
});

test('ringtone setting has real Telugu script', () => {
  assert.equal(translate('te', 'themeRingtone'), 'మెయిన్ థీమ్ అలర్ట్ ఉపయోగించండి');
  assert.match(translate('te', 'themeRingtoneDetail'), /[\u0C00-\u0C7F]/);
});

test('photo retention copy is translated and does not claim meal records are deleted', () => {
  const { translateUiText } = loadModule('../src/i18n/displayTranslations.js', { './translations.js': { translations } });
  for (const text of ['Meal history and nutrition are kept. Photos expire after seven days.',
    'Photos expire after 7 days. Meal history and nutrition are kept.', 'Previous meal records and nutrition will appear here.', '7 DAYS \u00b7 PHOTOS']) {
    const translated = translateUiText('te', text);
    assert.match(translated, /[\u0C00-\u0C7F]/);
    assert.equal(translated.includes('?'), false);
    assert.equal(translateUiText('en', text), text);
  }
});
