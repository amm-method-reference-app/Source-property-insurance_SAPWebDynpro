#!/usr/bin/env node
/*
 * Line counter for the synthetic property-insurance demo.
 *
 * Usage:  node scripts/loc.js [--json]
 *
 * For each group it reports:
 *   physical  - every line in the file
 *   code      - lines that are non-blank AND not comment-only
 *
 * Comment handling: "//" line comments and "/* ... *\/" block comments (including
 * javadoc) are removed before counting. A line that contains code plus a trailing
 * comment counts as code. Strings are tracked so "//" or "/*" inside a string
 * literal is not treated as a comment. SQL comments ("--") and "#" in properties
 * are handled per language. Build output, data, logs and tool folders are excluded.
 *
 * Groups:
 *   app      src/main/java            (application code)
 *   test     src/test/java            (test code)
 *   webdyn   src/webdynpro            (Web Dynpro UI, statically checked only, not compiled here)
 *   sql      db/*.sql                 (schema, reported separately)
 *   scripts  scripts/*.ps1, *.js      (tooling, reported separately)
 *   config   config/*                 (configuration, reported separately)
 */
'use strict';

const fs = require('fs');
const path = require('path');

const ROOT = path.resolve(__dirname, '..');
const EXCLUDE_DIRS = new Set(['build', 'data', 'logs', 'local', 'out', 'docs', 'node_modules', '.git']);

const GROUPS = [
  { name: 'app', dir: 'src/main/java', exts: ['.java'], style: 'c' },
  { name: 'test', dir: 'src/test/java', exts: ['.java'], style: 'c' },
  { name: 'webdyn', dir: 'src/webdynpro', exts: ['.java'], style: 'c' },
  // Design notes (*.component.txt, *.layout.txt) are plain text; reported as lines, not code.
  { name: 'webdynNotes', dir: 'src/webdynpro', exts: ['.txt'], style: 'hash' },
  { name: 'sql', dir: 'db', exts: ['.sql'], style: 'sql' },
  { name: 'scripts', dir: 'scripts', exts: ['.js', '.ps1'], style: 'js' },
  { name: 'config', dir: 'config', exts: ['.properties', '.template'], style: 'hash' },
];

function walk(dir, out) {
  if (!fs.existsSync(dir)) return out;
  for (const entry of fs.readdirSync(dir, { withFileTypes: true })) {
    if (entry.isDirectory()) {
      if (!EXCLUDE_DIRS.has(entry.name)) walk(path.join(dir, entry.name), out);
    } else {
      out.push(path.join(dir, entry.name));
    }
  }
  return out;
}

// Returns, for each physical line, the text with comments removed.
// style: 'c' = // and /* */ ; 'js' = same as c ; 'sql' = -- and /* */ ; 'hash' = # and ! at line start
function stripComments(text, style) {
  const lines = text.split(/\r?\n/);
  const result = [];
  let inBlock = false;
  for (const raw of lines) {
    let line = raw;
    let outStr = '';
    let i = 0;
    let inString = null; // '"' or "'"
    while (i < line.length) {
      const ch = line[i];
      const next = line[i + 1];
      if (inBlock) {
        const end = line.indexOf('*/', i);
        if (end === -1) { i = line.length; break; }
        inBlock = false;
        i = end + 2;
        continue;
      }
      if (inString) {
        outStr += ch;
        if (ch === '\\' && style !== 'sql') { outStr += next || ''; i += 2; continue; }
        if (ch === inString) inString = null;
        i++;
        continue;
      }
      if (style !== 'hash' && ch === '/' && next === '*') { inBlock = true; i += 2; continue; }
      if ((style === 'c' || style === 'js') && ch === '/' && next === '/') break;
      if (style === 'sql' && ch === '-' && next === '-') break;
      if (style === 'hash' && (ch === '#' || ch === '!') && outStr.trim() === '') break;
      if (ch === '"' || (ch === "'" && style !== 'hash')) { inString = ch; }
      outStr += ch;
      i++;
    }
    result.push({ raw, code: outStr });
  }
  return result;
}

function countFile(file, style) {
  const text = fs.readFileSync(file, 'utf8');
  const lines = stripComments(text, style);
  let physical = 0;
  let code = 0;
  for (const l of lines) {
    physical++;
    if (l.code.trim().length > 0) code++;
  }
  // A final newline produces an extra empty split element; do not count it.
  if (text.endsWith('\n') && physical > 0) physical--;
  return { physical, code };
}

function countGroup(group) {
  const base = path.join(ROOT, group.dir);
  const files = walk(base, []).filter(f => group.exts.includes(path.extname(f).toLowerCase()));
  const total = { files: 0, physical: 0, code: 0 };
  for (const f of files) {
    const c = countFile(f, group.style);
    total.files++;
    total.physical += c.physical;
    total.code += c.code;
  }
  return total;
}

function main() {
  const asJson = process.argv.includes('--json');
  const results = {};
  for (const g of GROUPS) results[g.name] = countGroup(g);
  results.appPlusTest = {
    files: results.app.files + results.test.files,
    physical: results.app.physical + results.test.physical,
    code: results.app.code + results.test.code,
  };
  if (asJson) {
    process.stdout.write(JSON.stringify(results, null, 2) + '\n');
    return;
  }
  const pad = (s, n) => String(s).padEnd(n);
  console.log(pad('group', 14) + pad('files', 8) + pad('physical', 12) + 'code (nonblank, non-comment)');
  for (const k of ['app', 'test', 'appPlusTest', 'webdyn', 'webdynNotes', 'sql', 'scripts', 'config']) {
    const r = results[k];
    console.log(pad(k, 14) + pad(r.files, 8) + pad(r.physical, 12) + r.code);
  }
  console.log('');
  console.log('Headline figure = appPlusTest.code (application + test code only).');
}

main();
