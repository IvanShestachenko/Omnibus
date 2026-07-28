import { spawnSync } from 'node:child_process';

const severityRank = {
  info: 0,
  low: 1,
  moderate: 2,
  high: 3,
  critical: 4,
};

// React Router's only remaining high advisory on the latest published release is limited to
// React Server Components action handling. This project is a client-only BrowserRouter SPA and
// does not enable RSC, framework/data-router actions, or server-side route execution. Keep this
// exception exact so any other advisory still fails CI.
const allowedAdvisories = new Map([
  [
    'https://github.com/advisories/GHSA-qwww-vcr4-c8h2',
    'React Server Components mode is not used by this BrowserRouter SPA',
  ],
]);

const npmCommand = process.platform === 'win32' ? 'npm.cmd' : 'npm';
const auditResult = spawnSync(npmCommand, ['audit', '--omit=dev', '--json'], {
  encoding: 'utf8',
});

if (!auditResult.stdout) {
  process.stderr.write(auditResult.stderr || 'npm audit produced no JSON output\n');
  process.exit(1);
}

let report;
try {
  report = JSON.parse(auditResult.stdout);
} catch {
  process.stderr.write(auditResult.stdout);
  process.stderr.write(auditResult.stderr || '');
  process.exit(1);
}

if (report.error) {
  process.stderr.write(`${report.error.summary || 'npm audit failed'}\n`);
  process.exit(1);
}

const vulnerabilities = report.vulnerabilities || {};

const collectAdvisories = (packageName, visited = new Set()) => {
  if (visited.has(packageName)) return [];
  visited.add(packageName);

  const vulnerability = vulnerabilities[packageName];
  if (!vulnerability) return [];

  return vulnerability.via.flatMap((entry) => {
    if (typeof entry === 'string') {
      return collectAdvisories(entry, visited);
    }
    return [entry];
  });
};

const allowed = new Map();
const failures = [];

for (const packageName of Object.keys(vulnerabilities)) {
  const advisories = collectAdvisories(packageName);
  for (const advisory of advisories) {
    const reason = allowedAdvisories.get(advisory.url);
    if (reason) {
      allowed.set(advisory.url, reason);
      continue;
    }

    if ((severityRank[advisory.severity] ?? severityRank.high) >= severityRank.high) {
      failures.push({
        packageName,
        severity: advisory.severity,
        title: advisory.title,
        url: advisory.url,
      });
    }
  }
}

for (const [url, reason] of allowed) {
  process.stdout.write(`Allowed non-applicable advisory: ${url} (${reason})\n`);
}

if (failures.length > 0) {
  const uniqueFailures = new Map(
    failures.map((failure) => [`${failure.packageName}:${failure.url}`, failure]),
  );
  for (const failure of uniqueFailures.values()) {
    process.stderr.write(
      `${failure.severity.toUpperCase()} ${failure.packageName}: ${failure.title} (${failure.url})\n`,
    );
  }
  process.exit(1);
}

process.stdout.write('No unapproved high or critical production advisories found.\n');
