// Keep these bounded domain names aligned with LiveUpdateConfig on the server.
export function responseTags(path) {
  const route = path.split('?')[0];
  if (route.startsWith('/notifications')) return ['notifications'];
  if (route.startsWith('/profile')) return ['profile'];
  if (route.startsWith('/leaderboard')) return ['leaderboard'];
  if (route.startsWith('/admin/member-access')) return ['access'];
  if (route.startsWith('/shared-members')) return ['shared', 'access'];
  if (route.includes('/journal')) return ['journal', 'access'];
  if (route.startsWith('/admin/hydration')) return ['hydration'];
  if (route.startsWith('/admin/attention')) return ['attention'];
  if (route.startsWith('/admin/products')) return ['products'];
  if (route.startsWith('/admin/plans') || route.startsWith('/plans')) return ['plan'];
  if (route.startsWith('/admin/')) return ['directory'];
  if (route.startsWith('/meal-posts')) return ['history'];
  if (route.startsWith('/meals')) return ['meals'];
  if (route.startsWith('/activities')) return ['activity'];
  if (route.startsWith('/dashboard') || route.startsWith('/water')) return ['today'];
  return ['other'];
}

export function mutationTags(path) {
  const route = path.split('?')[0];
  if (route === '/presence' || route === '/meals/analyze') return [];
  const summaries = ['today', 'directory', 'journal', 'shared', 'attention', 'leaderboard'];
  if (route === '/water' || route.endsWith('/water-goal')) return summaries;
  if (route.startsWith('/activities')) return [...summaries, 'activity'];
  if (route.startsWith('/meal-posts') || route.startsWith('/meals')) return [...summaries, 'meals', 'history', 'plan'];
  if (route.startsWith('/admin/member-access')) return ['access', 'shared', 'journal', 'directory', 'plan'];
  if (route.startsWith('/notifications')) return ['notifications'];
  if (route.startsWith('/admin/hydration')) return ['hydration', 'attention', 'shared'];
  if (route.startsWith('/admin/attention') || route.includes('/nudge')) return ['attention', 'shared', 'journal'];
  if (route.startsWith('/profile')) return [...summaries, 'profile'];
  if (route.startsWith('/admin/products')) return ['products', 'plan', 'meals'];
  if (route.startsWith('/plans') || route.startsWith('/admin/plans') || /^\/shared-members\/\d+\/plan/.test(route)) return [...summaries, 'plan', 'meals'];
  // Account lifecycle and unknown writes retain full invalidation compatibility.
  return null;
}

export function tagsOverlap(left, right) {
  return !left || !right || left.some((tag) => right.includes(tag));
}
