// What the specs share: the console, the probe plugin, the database and the plugin's own commands.
import { Vec3 } from 'vec3';
import { readFileSync, writeFileSync } from 'node:fs';
import { join } from 'node:path';
import mysql from 'mysql2/promise';
import { parseDocument } from 'yaml';
import { expect, sleep, waitUntil, type PlayerWrapper, type TestContext } from '@plugwright/runner';

export type Server = TestContext['server'];

export const WORLD = 'e2e_flat';
/** The height a player stands at in the flat world; the grass is one below. */
export const GROUND = -60;

/** Runs `/probe ...` and returns its answer; an error answer throws. */
export async function probe(server: Server, ...args: (string | number)[]): Promise<string> {
    const command = `probe ${args.join(' ')}`;
    const reply = (await server.execute(command)).replace(/§./g, '');
    const line = reply.split('\n').map(l => l.trim()).filter(l => l.startsWith('probe: ')).pop();
    if (line === undefined) throw new Error(`${command}: unexpected reply ${JSON.stringify(reply)}`);
    const answer = line.slice('probe: '.length);
    if (answer.startsWith('error')) throw new Error(`${command}: ${answer}`);
    return answer;
}

export interface At { x: number; y: number; z: number }

export interface PlayerState {
    uuid: string; world: string;
    x: number; y: number; z: number; yaw: number; pitch: number;
    health: number; openInventory: string; vehicle?: string;
    items: (string | null)[]; cursor?: string; book?: string;
}

export const state = async (server: Server, player: PlayerWrapper): Promise<PlayerState> =>
    JSON.parse(await probe(server, 'state', player.username));

export const uuidOf = async (server: Server, player: PlayerWrapper): Promise<string> =>
    (await state(server, player)).uuid;

export interface Mute {
    id: number; reason: string; operator: string; permanent: boolean; endsAt: number | null; active: boolean;
}

export const sees = async (server: Server, viewer: PlayerWrapper, target: PlayerWrapper): Promise<boolean> =>
    await probe(server, 'sees', viewer.username, target.username) === 'true';

export const mutes = async (server: Server, uuid: string): Promise<Mute[]> =>
    JSON.parse(await probe(server, 'mutes', uuid));

export const groups = async (server: Server, uuid: string): Promise<string[]> =>
    JSON.parse(await probe(server, 'groups', uuid));

export const activeMutes = async (server: Server, uuid: string): Promise<Mute[]> =>
    (await mutes(server, uuid)).filter(mute => mute.active);

/** The deport and undeport events fired for this player since the last call. */
export const events = async (server: Server, uuid: string): Promise<Record<string, unknown>[]> =>
    JSON.parse(await probe(server, 'events', uuid));

/** A place in the flat world, as arguments for {@link probe}. */
export const place = (at: At): [string, number, number, number] => [WORLD, at.x, at.y, at.z];

/** Within reach of somebody who stands at `at`, but not in their way. */
export const near = (at: At): At => ({ ...at, x: at.x + 2 });

/** The items lying around a place in the flat world. */
export const drops = async (server: Server, at: At): Promise<string[]> =>
    JSON.parse(await probe(server, 'drops', ...place(at)));

export const block = (server: Server, at: At): Promise<string> => probe(server, 'block', ...place(at));

export const blockAt = (player: PlayerWrapper, at: At) => player.bot.blockAt(new Vec3(at.x, at.y, at.z))!;

/** Places a block, in Minecraft's own notation for its state, and waits until the bot sees it. */
export async function put(server: Server, player: PlayerWrapper, at: At, type: string): Promise<void> {
    await probe(server, 'set', ...place(at), type);
    const name = type.split('[')[0];
    await waitUntil(() => blockAt(player, at)?.name === name, { timeout: 5000, message: `the bot never saw ${name}` });
}

export async function hold(player: PlayerWrapper, item: string, hand: 'hand' | 'off-hand' = 'hand'): Promise<void> {
    await player.giveItem(item, 1);
    await player.bot.equip(player.bot.inventory.items().find(i => i.name === item)!, hand);
}

/** What every denial ends in, so that none can slip through a check for silence. */
export const DENIAL = 'while deported!';

/**
 * Waits for a bot action to end. One that the server refuses may never do so, hence the other ways out; whether it
 * worked is for an assertion on the server.
 */
export async function attempt(player: PlayerWrapper, action: Promise<unknown>): Promise<void> {
    let ended = false;
    const end = () => { ended = true; };
    action.then(end, end);
    await waitUntil(() => ended || player.messageBuffer.some(m => m.includes(DENIAL)), { timeout: 2000, interval: 50 })
        .catch(() => undefined);
}

/** Disconnects a player and waits until the server has noticed. */
export async function leave(server: Server, player: PlayerWrapper): Promise<void> {
    const name = player.username;
    await server.session.disconnectBot(player.bot, name);
    await waitUntil(async () => !(await server.execute('minecraft:list')).includes(name), { timeout: 10000 });
}

/** Presses the drop key, as a player does. Mineflayer's own toss clicks in the inventory instead. */
export function pressDrop(player: PlayerWrapper): void {
    const bot = player.bot as any;
    // 26.3 put a new action before this one.
    const dropItem = bot.supportFeature('playerActionChangeDestroyDirection') ? 5 : 4;
    bot._client.write('block_dig', {
        status: dropItem, location: new Vec3(0, 0, 0), face: 0, sequence: bot._nextSequence(),
    });
}

// Wording ----------------------------------------------------------------------------------------

/** A file as the plugin ships it. Specs run in e2e/src/test/e2e. */
const shipped = (name: string) => parseDocument(readFileSync(join('../../../../src/main/resources', name), 'utf8'));

const LANGUAGE = shipped('language.yml');
const FORMATTING = /^(\/.*|#[0-9a-f]{6}|click:.*|bold|white|gold|(dark_)?gr[ae]y|red|green|yellow)$/;
const escape = (literal: string): string => literal.replace(/[.*+?^${}()|[\]\\]/g, '\\$&');

/**
 * A message of language.yml as a player reads it, with its slots filled. A slot whose value is only known to the
 * server takes a pattern, and then the whole message is one. LiveTestCoverageTest looks for calls of this.
 */
export function text(key: string, slots?: Record<string, string>): string;
export function text(key: string, slots: Record<string, string | RegExp>): RegExp;
export function text(key: string, slots: Record<string, string | RegExp> = {}): string | RegExp {
    const template = LANGUAGE.get(key);
    if (typeof template !== 'string') throw new Error(`language.yml has no ${key}`);
    const unused = new Set(Object.keys(slots));
    const parts = template.split(/<([^>]*)>/).map((part, index): string | RegExp => {
        if (index % 2 === 0) return part;
        if (part in slots) {
            unused.delete(part);
            return slots[part];
        }
        if (FORMATTING.test(part)) return '';
        throw new Error(`${key} also needs <${part}>`);
    });
    if (unused.size > 0) throw new Error(`${key} has no <${[...unused].join('>, <')}>`);
    return parts.every(part => typeof part === 'string') ? parts.join('')
        : new RegExp(parts.map(part => typeof part === 'string' ? escape(part) : part.source).join(''));
}

// Chat -------------------------------------------------------------------------------------------

/** The connections that have sent a line. */
const chatting = new WeakSet<object>();

/** Clears the player's messages and sends a line, so the next assertion only sees what followed it. */
export async function say(player: PlayerWrapper, line: string): Promise<void> {
    player.clearMessages();
    player.chat(line);
    if (chatting.has(player.bot)) return;
    chatting.add(player.bot);
    // A line sent the moment a bot spawns can arrive before its client settings.
    for (let attempt = 0; attempt < 10; attempt++) {
        await sleep(150);
        if (!player.messageBuffer.some(m => m.includes('Chat disabled in client options'))) return;
        player.clearMessages();
        player.chat(line);
    }
}

/** Fails if `line` reaches the player within `ms`. */
export async function neverReceives(player: PlayerWrapper, line: string | RegExp, ms = 1500): Promise<void> {
    await sleep(ms);
    await expect(player).not.toHaveReceivedMessage(line, { timeout: 0 });
}

/** Every action bar the player receives from now on, as the raw packet text. */
export function actionBars(player: PlayerWrapper): string[] {
    const seen: string[] = [];
    const client = (player.bot as unknown as { _client: NodeJS.EventEmitter })._client;
    client.on('action_bar', (data: unknown) => seen.push(JSON.stringify(data)));
    client.on('system_chat', (data: { isActionBar?: boolean }) => {
        if (data.isActionBar) seen.push(JSON.stringify(data));
    });
    return seen;
}

/** A connected operator, who holds every Deportation permission by default. */
export async function staff(ctx: Pick<TestContext, 'createPlayer' | 'server' | 'cleanup'>): Promise<PlayerWrapper> {
    const player = await ctx.createPlayer();
    await player.makeOp();
    ctx.cleanup(() => player.deOp());
    return player;
}

/** Gives one permission, and nothing else, through LuckPerms. */
export async function grant(server: Server, player: PlayerWrapper, node: string): Promise<void> {
    await server.execute(`lp user ${player.username} permission set ${node} true`);
    await waitUntil(async () => await probe(server, 'perm', player.username, node) === 'true',
        { timeout: 10000, message: `${player.username} never gained ${node}` });
}

// Deporting --------------------------------------------------------------------------------------

export const PERMANENT = text('time-permanent');

interface Order {
    reason?: string;
    /** Has to be spelled as the plugin writes a duration. */
    time?: string;
}

async function order(actor: PlayerWrapper, target: string, { reason = 'griefing', time }: Order,
                     confirmation: (slots: Record<string, string>) => string): Promise<void> {
    await say(actor, `/deport ${target} --reason ${reason}${time ? ` --time ${time}` : ''}`);
    await expect(actor).toHaveReceivedMessage(
        confirmation({ player: target, reason, time: time ?? PERMANENT }), { timeout: 10000 });
}

/** Deports somebody who is not deported yet. */
export const deport = (actor: PlayerWrapper, target: string, options: Order = {}): Promise<void> =>
    order(actor, target, options, slots => text('player-deported', slots));

/** Deports somebody again. */
export const amend = (actor: PlayerWrapper, target: string, options: Order = {}): Promise<void> =>
    order(actor, target, options, slots => text('deportation-updated', slots));

export async function undeport(actor: PlayerWrapper, target: string): Promise<void> {
    await say(actor, `/undeport ${target}`);
    await expect(actor).toHaveReceivedMessage(text('player-undeported', { player: target }), { timeout: 10000 });
}

/** What the player is told when they are deported. */
export const deportedFor = (reason: string): RegExp => text('player-deported-notification', { reason, time: /.+/ });

/** What the player is told when their deportation is changed. */
export const changedTo = (reason: string): RegExp =>
    text('deportation-changed-notification', { reason, time: /.+/ });

/** Acts through DeportationActions as another plugin would, and returns the outcome and the warnings. */
export async function act(server: Server, action: 'lift' | 'change', uuid: string, mute: number,
                          ...rest: (string | number)[]): Promise<string> {
    await probe(server, action, uuid, mute, ...rest);
    let answer = 'pending';
    await waitUntil(async () => (answer = await probe(server, 'answer', uuid)) !== 'pending', { timeout: 15000 });
    return answer;
}

/** The line of `/checkdeport` that shows one event. */
export const historyLine = (event: string, operator: string, reason: string): RegExp =>
    text('history-line', { event, operator, when: /.+ UTC/, reason });

// The database -----------------------------------------------------------------------------------

export async function sql<T = Record<string, any>>(server: Server, query: string, values: unknown[] = []): Promise<T[]> {
    const doc = parseDocument(readConfig(server, 'config.yml'));
    const at = (key: string) => doc.getIn(['database', key]) as string;
    const connection = await mysql.createConnection({
        host: at('hostname'), port: Number(at('port')), database: at('database'),
        user: at('username'), password: at('password'), multipleStatements: true,
    });
    try {
        const [rows] = await connection.query(query, values);
        return rows as T[];
    } finally {
        await connection.end();
    }
}

/** The player's row, or undefined when they are not deported. */
export const deportation = async (server: Server, name: string) =>
    (await sql(server, 'SELECT * FROM deported_players WHERE player_name = ?', [name])).at(0);

/** A player's history, oldest first. */
export const history = (server: Server, name: string) =>
    sql(server, 'SELECT * FROM deportation_history WHERE player_name = ? ORDER BY id', [name]);

export const historyEvents = async (server: Server, name: string): Promise<string[]> =>
    (await history(server, name)).map(entry => entry.event_type);

/** What another server on this database stores for a deportation. Undone after the test. */
export async function deportElsewhere(ctx: Pick<TestContext, 'server' | 'cleanup'>, uuid: string, name: string): Promise<void> {
    await probe(ctx.server, 'deport-elsewhere', uuid, name, ELSEWHERE);
    ctx.cleanup(() => releaseElsewhere(ctx.server, uuid));
}

/** The reason {@link deportElsewhere} gives. */
export const ELSEWHERE = 'done elsewhere';

/** What another server on this database stores for a new reason. */
export async function changeElsewhere(server: Server, uuid: string, reason: string): Promise<void> {
    expect(await probe(server, 'change-elsewhere', uuid, reason)).toBe('true');
}

/** What another server on this database stores for `/undeport`. Does nothing when there is no deportation. */
export async function releaseElsewhere(server: Server, uuid: string, operator?: string): Promise<void> {
    await probe(server, 'release-elsewhere', uuid, ...(operator ? [operator] : []));
}

/** This server looks for such changes every five seconds. */
export const NOTICED = { timeout: 10000 };

// Configuration ----------------------------------------------------------------------------------

const file = (server: Server, name: string): string => {
    if (!server.directory) throw new Error('This environment has no server directory');
    return join(server.directory, 'plugins', 'Deportation', name);
};
export const readConfig = (server: Server, name: string): string => readFileSync(file(server, name), 'utf8');
export const writeConfig = (server: Server, name: string, text: string): void => writeFileSync(file(server, name), text);

export async function reload(admin: PlayerWrapper): Promise<void> {
    await say(admin, '/deportation reload');
    await expect(admin).toHaveReceivedMessage(text('reload-success'), { timeout: 10000 });
}

/** Puts these live files back after the test, and reloads them. */
export function restoreAfter(ctx: Pick<TestContext, 'server' | 'cleanup'>, admin: PlayerWrapper, ...names: string[]): void {
    const originals = names.map(name => [name, readConfig(ctx.server, name)]);
    ctx.cleanup(async () => {
        for (const [name, original] of originals) writeConfig(ctx.server, name, original);
        await reload(admin);
    });
}

/** The live file with some values changed, by dotted path. */
export function edited(server: Server, name: string, changes: Record<string, unknown>): string {
    const doc = parseDocument(readConfig(server, name));
    for (const [path, value] of Object.entries(changes)) doc.setIn(path.split('.'), value);
    return doc.toString();
}

/** Sets values in a live file and reloads; the original comes back after the test. */
export async function configure(ctx: Pick<TestContext, 'server' | 'cleanup'>, admin: PlayerWrapper,
                                changes: Record<string, unknown>, name = 'config.yml'): Promise<void> {
    restoreAfter(ctx, admin, name);
    writeConfig(ctx.server, name, edited(ctx.server, name, changes));
    await reload(admin);
}

const RESTRICTIONS = Object.keys(shipped('config.yml').toJS().restrictions);

/** Switches every restriction off except those named, so a denial can only come from them. */
export const onlyRestrict = (...names: string[]): Record<string, boolean> =>
    Object.fromEntries(RESTRICTIONS.map(name => [`restrictions.${name}`, names.includes(name)]));

// Places -----------------------------------------------------------------------------------------

let nextPlot = 0;

/** Stands the player on an untouched plot of the flat world and returns its block coordinates. */
export async function plot(server: Server, player: PlayerWrapper): Promise<At> {
    await probe(server, 'world', WORLD);
    const at = { x: 1000 + 100 * nextPlot++, y: GROUND, z: 0 };
    await probe(server, 'tp', player.username, WORLD, at.x + 0.5, at.y, at.z + 0.5);
    await waitUntil(() => Math.abs(player.bot.entity.position.x - at.x - 0.5) < 1 && player.bot.entity.onGround,
        { timeout: 15000, message: `${player.username} never reached its plot` });
    await player.bot.waitForChunksToLoad();
    return at;
}
