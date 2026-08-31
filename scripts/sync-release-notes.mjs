#!/usr/bin/env node
//
// Rewrites GitLab Release descriptions from CHANGELOG.md.
//
// The CI release job published every release before v0.12.1 with the "No CHANGELOG entry"
// fallback: inside an awk string literal `\[` collapses to `[`, so the header pattern was a
// character class and never matched. Re-running those tag pipelines does not help — each old tag
// points at a commit that still contains the broken extraction — so the descriptions have to be
// pushed over the API once.
//
// Usage:
//   GITLAB_TOKEN=<token with api scope> node scripts/sync-release-notes.mjs            # dry run
//   GITLAB_TOKEN=<token with api scope> node scripts/sync-release-notes.mjs --apply
//
// Only the description is touched. A tag with no CHANGELOG section is left alone.

import { readFileSync } from 'node:fs';

const HOST = process.env.GITLAB_HOST ?? 'https://gitlab.fel.cvut.cz';
const PROJECT = encodeURIComponent(process.env.GITLAB_PROJECT ?? 'plokhmyk/nss');
const TOKEN = process.env.GITLAB_TOKEN ?? process.env.GITLAB_PRIVATE_TOKEN;
const APPLY = process.argv.includes('--apply');
const PRINT_ONLY = process.argv.includes('--print');

if (!TOKEN && !PRINT_ONLY) {
  console.error(
    'Set GITLAB_TOKEN to a personal access token with the `api` scope.\n' +
      'GitLab → User settings → Access tokens. The token is read from the environment and is\n' +
      'never written to a file by this script.'
  );
  process.exit(1);
}

const api = async (method, path, body) => {
  const response = await fetch(`${HOST}/api/v4/projects/${PROJECT}${path}`, {
    method,
    headers: {
      'PRIVATE-TOKEN': TOKEN,
      ...(body ? { 'Content-Type': 'application/json' } : {}),
    },
    ...(body ? { body: JSON.stringify(body) } : {}),
  });
  const text = await response.text();
  let payload = null;
  try {
    payload = text ? JSON.parse(text) : null;
  } catch {
    payload = { message: text.slice(0, 200) };
  }
  return { status: response.status, ok: response.ok, payload };
};

// Sections run from one `## [x.y.z]` header to the next, minus the trailing `---` separator.
const parseChangelog = () => {
  const lines = readFileSync('CHANGELOG.md', 'utf8').split(/\r?\n/);
  const sections = [];
  let current = null;
  for (const line of lines) {
    const header = /^## \[(\d+\.\d+\.\d+)\]/.exec(line);
    if (header) {
      current = { version: header[1], body: [] };
      sections.push(current);
      continue;
    }
    if (current) current.body.push(line);
  }
  return sections.map(({ version, body }) => {
    while (body.length && body[body.length - 1].trim() === '') body.pop();
    if (body.length && body[body.length - 1].trim() === '---') body.pop();
    while (body.length && body[body.length - 1].trim() === '') body.pop();
    while (body.length && body[0].trim() === '') body.shift();
    return { version, description: body.join('\n') };
  });
};

const sections = parseChangelog();

// `--print` needs no credentials: it shows what would be sent as each release description.
if (PRINT_ONLY) {
  for (const { version, description } of sections) {
    const lines = description ? description.split('\n') : [];
    console.log(`v${version} — ${lines.length} lines`);
    console.log(lines.slice(0, 3).map(l => `    ${l}`).join('\n'));
    console.log('');
  }
  process.exit(0);
}

console.log(`${sections.length} versions in CHANGELOG.md · ${APPLY ? 'APPLY' : 'dry run'}\n`);

let updated = 0;
let created = 0;
let unchanged = 0;
let skipped = 0;
let failed = 0;

for (const { version, description } of sections) {
  const tag = `v${version}`;
  if (!description) {
    console.log(`  skip     ${tag} — empty CHANGELOG section`);
    skipped += 1;
    continue;
  }

  const release = await api('GET', `/releases/${tag}`);

  if (release.status === 404) {
    const tagRef = await api('GET', `/repository/tags/${tag}`);
    if (tagRef.status === 404) {
      console.log(`  skip     ${tag} — no such tag`);
      skipped += 1;
      continue;
    }
    if (!APPLY) {
      console.log(`  create   ${tag} — tag exists, no release yet`);
      created += 1;
      continue;
    }
    const result = await api('POST', '/releases', {
      tag_name: tag,
      name: `Omnibus ${tag}`,
      description,
    });
    if (result.ok) {
      console.log(`  created  ${tag}`);
      created += 1;
    } else {
      console.log(`  FAILED   ${tag} — ${result.status} ${result.payload?.message ?? ''}`);
      failed += 1;
    }
    continue;
  }

  if (!release.ok) {
    console.log(`  FAILED   ${tag} — ${release.status} ${release.payload?.message ?? ''}`);
    failed += 1;
    continue;
  }

  if ((release.payload.description ?? '').trim() === description.trim()) {
    console.log(`  ok       ${tag} — already matches`);
    unchanged += 1;
    continue;
  }

  const before = (release.payload.description ?? '').split('\n')[0].slice(0, 60);
  if (!APPLY) {
    console.log(`  update   ${tag} — currently: ${before || '(empty)'}`);
    updated += 1;
    continue;
  }

  const result = await api('PUT', `/releases/${tag}`, { description });
  if (result.ok) {
    console.log(`  updated  ${tag}`);
    updated += 1;
  } else {
    console.log(`  FAILED   ${tag} — ${result.status} ${result.payload?.message ?? ''}`);
    failed += 1;
  }
}

console.log(
  `\n${APPLY ? 'applied' : 'would apply'}: ${updated} updated, ${created} created, ` +
    `${unchanged} already correct, ${skipped} skipped, ${failed} failed`
);
process.exit(failed ? 1 : 0);
