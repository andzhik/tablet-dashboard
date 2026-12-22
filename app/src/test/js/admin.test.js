// Runs the admin page's own route filter code against a stubbed API.
const { test } = require('node:test');
const assert = require('node:assert');
const { readFileSync } = require('node:fs');
const { join } = require('node:path');

const html = readFileSync(join(__dirname, '../../main/assets/admin.html'), 'utf8');
const source = ['function toggle', 'async function saveStops'].map(start => {
  const from = html.indexOf(`\n${start}(`);
  assert.notEqual(from, -1, `${start} is missing from admin.html`);
  return html.slice(from, html.indexOf('\n}\n', from) + 3);
}).join('');

function page(stops) {
  const sent = [];
  const api = async (method, path, body) => { sent.push(body.stops); return {}; };
  const functions = new Function('state', 'api', 'apply', 'say', `${source}; return { toggle, saveStops };`);
  return { sent, ...functions({ stops }, api, () => {}, () => {}) };
}

const route = (id, shown) => ({ id, shown });

test('saving keeps a filter while the timetable is not loaded', () => {
  const stops = [{ id: 'A', filter: ['211'], routes: [] }, { id: 'B', filter: null, routes: [] }];
  const { sent, saveStops } = page(stops);
  saveStops(stops, '');
  assert.deepEqual(sent, [[{ id: 'A', routes: ['211'] }, { id: 'B' }]]);
});

test('hiding a route keeps chosen routes that the timetable does not list', () => {
  const stop = { id: 'A', filter: ['747', '211', '405'], routes: [route('211', true), route('405', true), route('425', false)] };
  const { sent, toggle } = page([stop]);
  toggle(stop, stop.routes[1], { checked: false });
  assert.deepEqual(sent, [[{ id: 'A', routes: ['747', '211'] }]]);
});

test('hiding a route when all are shown keeps the others', () => {
  const stop = { id: 'A', filter: null, routes: [route('211', true), route('405', true)] };
  const { sent, toggle } = page([stop]);
  toggle(stop, stop.routes[0], { checked: false });
  assert.deepEqual(sent, [[{ id: 'A', routes: ['405'] }]]);
});

test('showing every route removes the filter', () => {
  const stop = { id: 'A', filter: ['211'], routes: [route('211', true), route('405', false)] };
  const { sent, toggle } = page([stop]);
  toggle(stop, stop.routes[1], { checked: true });
  assert.deepEqual(sent, [[{ id: 'A' }]]);
});

test('the last shown route cannot be hidden', () => {
  const stop = { id: 'A', filter: ['211'], routes: [route('211', true), route('405', false)] };
  const { sent, toggle } = page([stop]);
  const box = { checked: false };
  toggle(stop, stop.routes[0], box);
  assert.equal(box.checked, true);
  assert.deepEqual([sent, stop.filter], [[], ['211']]);
});
