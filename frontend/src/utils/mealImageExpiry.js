const DAY_MS = 24 * 60 * 60 * 1000;
export const isMealImage = (uri) => /\/meal-posts\/[^/?]+\/image(?:[?#]|$)/i.test(uri || '');
export const imageExpiryTime = (value) => {
  if (!value) return null;
  const number = typeof value === 'number' || /^\d+$/.test(String(value)) ? Number(value) : Date.parse(value);
  return Number.isFinite(number) && number > 0 ? number : null;
};
export const uriExpiryTime = (uri) => {
  const value = /[?&]expires=([^&#]+)/.exec(uri || '')?.[1];
  try { return imageExpiryTime(value ? decodeURIComponent(value) : null); }
  catch { return 0; }
};
export const mealImageExpiresAt = (meal) => imageExpiryTime(meal?.imageExpiresAt)
  ?? uriExpiryTime(meal?.imageUrl || meal?.imageUri)
  ?? (imageExpiryTime(meal?.postedAt) != null ? imageExpiryTime(meal.postedAt) + 7 * DAY_MS : null);
export const imageExpired = (expiresAt, now = Date.now()) => expiresAt != null && now >= expiresAt;
export const withImageExpiry = (uri, expiresAt) => {
  if (!uri || !expiresAt || /[?&]expires=/.test(uri)) return uri;
  return `${uri}${uri.includes('?') ? '&' : '?'}expires=${expiresAt}`;
};
export const cacheExpiry = (uri, explicit) => {
  const expiry = imageExpiryTime(explicit) ?? uriExpiryTime(uri);
  // Old meal URLs have no trustworthy deadline. Fail closed until fresh metadata is fetched.
  return isMealImage(uri) && expiry == null ? 0 : expiry;
};
export const requireUnexpiredImage = (uri, expiresAt, now = Date.now()) => {
  const expiry = cacheExpiry(uri, expiresAt);
  if (expiry === 0 || imageExpired(expiry, now)) throw new Error('Photo expired; nutrition and meal history remain available');
  return expiry;
};
