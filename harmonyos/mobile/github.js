// Used by the workbench and the optional read-only model tool. Do not accept arbitrary URLs.
function releaseParameters(args) {
  const { repo, tag, channel = 'stable', asset = '', page = 1 } = args;
  if (Object.keys(args).some(k => !['repo','tag','channel','asset','page'].includes(k)) ||
      typeof repo !== 'string' || !/^[a-zA-Z0-9][a-zA-Z0-9-]{0,38}\/[a-zA-Z0-9_.-]{1,100}$/.test(repo) ||
      /\/\.{1,2}$/.test(repo) || !['stable','recent'].includes(channel) ||
      !Number.isInteger(page) || page < 1 || page > 1000 || typeof asset !== 'string' || asset.length > 128 ||
      (channel === 'recent' && (asset || page !== 1)) ||
      (tag !== undefined && ('channel' in args || !validReleaseTag(tag)))) throw Error('请填写公开仓库 owner/repo 和有效的版本标签。');
  return [repo, tag ? 'tag' : channel, tag || ''];
}
function validReleaseTag(tag) {
  return typeof tag === 'string' && tag.length > 0 && tag.length <= 160 && !/[\x00-\x20\x7f\s?#%\\]/.test(tag) &&
    !tag.includes('..') && !tag.split('/').some(p => !p || p === '.');
}
function releaseSummary(args, json) {
  const [repo, channel, tag] = releaseParameters(args);
  const item = value => {
    if (!validReleaseTag(value?.tag_name) || value.draft !== false || typeof value.prerelease !== 'boolean' ||
        (tag && tag !== value.tag_name) || (channel === 'stable' && value.prerelease)) return null;
    return { tag: value.tag_name, prerelease: value.prerelease,
      published: typeof value.published_at === 'string' ? value.published_at.slice(0,32) : null,
      url: 'https://github.com/' + repo + '/releases/tag/' + encodeURIComponent(value.tag_name) };
  };
  if (channel === 'recent' && Array.isArray(json)) return { repo, recent: json.slice(0,5).map(item).filter(Boolean) };
  const meta = item(json);
  if (channel === 'recent' || !meta || !Array.isArray(json.assets)) throw Error('返回的内容与公开版本不匹配。');
  const assets = [];
  for (const value of json.assets) {
    try {
      const { name, state, size, digest, browser_download_url: raw } = value;
      if (state !== 'uploaded' || typeof name !== 'string' || !name || name.length > 255 || /[\x00-\x1f\x7f/\\]/.test(name) ||
          !name.toLowerCase().includes((args.asset || '').trim().toLowerCase()) || typeof raw !== 'string' || raw.length > 4096) continue;
      const url = new URL(raw);
      const path = url.pathname.slice(1).split('/').map(decodeURIComponent);
      if (url.origin !== 'https://github.com' || url.username || url.password || url.search || url.hash || path.length !== 6 ||
          path.slice(0,2).join('/').toLowerCase() !== repo.toLowerCase() || path[2] !== 'releases' || path[3] !== 'download' ||
          path[4] !== meta.tag || path[5] !== name) continue;
      assets.push({ name, url: url.href, bytes: Number.isSafeInteger(size) && size >= 0 ? size : null,
        sha256: typeof digest === 'string' && /^sha256:[0-9a-f]{64}$/i.test(digest) ? digest.slice(7) : null });
    } catch { /* Ignore malformed entries without hiding usable assets. */ }
  }
  const start = ((args.page || 1) - 1) * 12;
  return { repo, ...meta, assetCount: json.assets.length, matches: assets.length,
    assets: assets.slice(start, start + 12), nextPage: start + 12 < assets.length ? start / 12 + 2 : undefined };
}
