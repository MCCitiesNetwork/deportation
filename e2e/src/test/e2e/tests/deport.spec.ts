import { test, expect } from '@plugwright/runner';
import {
    PERMANENT, activeMutes, amend, changedTo, configure, deport, deportation, deportedFor, events, grant, groups, history,
    historyEvents, leave, mutes, neverReceives, probe, say, sees, sql, staff, text, undeport, uuidOf,
} from '../support/deportation.js';

const HOUR = 3600_000;

test('deport: every part of a timed deportation is applied', async ctx => {
    const { player, server } = ctx;
    const mod = await staff(ctx);
    const [uuid, modUuid] = [await uuidOf(server, player), await uuidOf(server, mod)];
    await events(server, uuid);
    player.clearMessages();

    await deport(mod, player.username, { reason: 'breaking the spawn', time: '1h' });
    await expect(player).toHaveReceivedMessage(
        text('player-deported-notification', { reason: 'breaking the spawn', time: /(1h|59m)/ }));

    const row = (await deportation(server, player.username))!;
    expect(row.reason).toBe('breaking the spawn');
    expect(row.deportation_group).toBe('deported');

    const [mute] = await mutes(server, uuid);
    expect(mute.active).toBe(true);
    expect(mute.operator).toBe(modUuid);
    expect(mute.reason).toContain('Deportation: breaking the spawn (Expiry: ');
    expect(Math.abs(mute.endsAt! - Date.now() - HOUR)).toBeLessThan(60_000);

    expect(await groups(server, uuid)).toContain('deported');
    expect(await sees(server, mod, player)).toBe(false);

    const [event] = await events(server, uuid);
    expect(event.type).toBe('deported');
    expect(event.reason).toBe('breaking the spawn');
    expect(event.update).toBe(false);
    expect(event.mainThread).toBe(true);

    expect(await historyEvents(server, player.username)).toEqual(['DEPORT']);
});

test('deport: --time before --reason means the same', async ctx => {
    const mod = await staff(ctx);
    await say(mod, `/deport ${ctx.player.username} --time 1d2h --reason two words`);
    await expect(mod).toHaveReceivedMessage(text('player-deported', {
        player: ctx.player.username, reason: 'two words', time: '1d 2h',
    }));
});

for (const time of [undefined, 'perm']) {
    test(`deport: is permanent with --time ${time ?? 'left out'}`, async ctx => {
        const mod = await staff(ctx);
        await say(mod, `/deport ${ctx.player.username} --reason x${time ? ` --time ${time}` : ''}`);
        await expect(mod).toHaveReceivedMessage(text('player-deported', {
            player: ctx.player.username, reason: 'x', time: PERMANENT,
        }));
        const [mute] = await mutes(ctx.server, await uuidOf(ctx.server, ctx.player));
        expect(mute.permanent).toBe(true);
        expect(mute.reason).toBe('Deportation: x (Expiry: None)');
    });
}

test('deport: a missing reason shows the syntax', async ctx => {
    const mod = await staff(ctx);
    await say(mod, `/deport ${ctx.player.username}`);
    await expect(mod).toHaveReceivedMessage(
        text('syntax-error', { syntax: '/deport <player> --reason <reason> [--time <time>]' }));
    expect(await history(ctx.server, ctx.player.username)).toHaveLength(0);
});

for (const time of ['soon', '0s']) {
    test(`deport: --time ${time} is refused`, async ctx => {
        const mod = await staff(ctx);
        await say(mod, `/deport ${ctx.player.username} --reason x --time ${time}`);
        await expect(mod).toHaveReceivedMessage(text('invalid-time-format'));
        expect(await history(ctx.server, ctx.player.username)).toHaveLength(0);
    });
}

test('deport: somebody who never played is not found', async ctx => {
    const mod = await staff(ctx);
    await say(mod, '/deport NeverSeen_1 --reason x');
    await expect(mod).toHaveReceivedMessage(text('player-not-found', { player: 'NeverSeen_1' }), { timeout: 10000 });
});

test('deport: an offline player is deported and finds out on return', { timeout: 60000 }, async ctx => {
    const { player, server } = ctx;
    const mod = await staff(ctx);
    const uuid = await uuidOf(server, player);
    const name = player.username;
    await leave(server, player);

    await deport(mod, name, { time: '1h' });
    expect(await groups(server, uuid)).toContain('deported');

    await player.rejoin();
    expect(await sees(server, mod, player)).toBe(false);
});

test('deport: deporting again amends the same record', async ctx => {
    const { player, server } = ctx;
    const mod = await staff(ctx);
    const uuid = await uuidOf(server, player);
    await deport(mod, player.username, { reason: 'first' });
    const before = (await deportation(server, player.username))!;
    await events(server, uuid);
    player.clearMessages();

    await amend(mod, player.username, { reason: 'second', time: '2h' });
    await expect(player).toHaveReceivedMessage(changedTo('second'));
    await neverReceives(player, deportedFor('second'), 0);

    const after = (await deportation(server, player.username))!;
    expect(after.reason).toBe('second');
    expect(String(after.created_at)).toBe(String(before.created_at));
    const all = await mutes(server, uuid);
    expect(all).toHaveLength(1);
    expect(all[0].reason).toContain('Deportation: second');
    expect((await events(server, uuid))[0].update).toBe(true);
    expect(await historyEvents(server, player.username)).toEqual(['DEPORT', 'AMEND']);
});

test('deport: two at once leave one consistent deportation', async ctx => {
    const { player, server } = ctx;
    const [one, two] = [await staff(ctx), await staff(ctx)];
    const uuid = await uuidOf(server, player);
    one.chat(`/deport ${player.username} --reason from one`);
    two.chat(`/deport ${player.username} --reason from two`);
    await expect.poll(() => historyEvents(server, player.username), { timeout: 15000 }).toEqual(['DEPORT', 'AMEND']);
    await expect.poll(() => activeMutes(server, uuid)).toHaveLength(1);
});

test('deport: other staff are told, and nobody else', async ctx => {
    const { player, server } = ctx;
    const mod = await staff(ctx);
    const colleague = await ctx.createPlayer();
    await grant(server, colleague, 'deportation.deport');
    const bystander = await ctx.createPlayer();
    const line = text('staff-deportation-notification', {
        player: player.username, sender: mod.username, reason: 'x', time: '5m',
    });

    await say(mod, `/deport ${player.username} --reason x --time 5m`);

    await expect(colleague).toHaveReceivedMessage(line);
    // All staff are told in the same tick, so anybody told by mistake would be too.
    await neverReceives(bystander, line, 250);
    await neverReceives(mod, line, 0);
});

test('deport: the console can deport, under its own name', async ctx => {
    const { player, server } = ctx;
    const mod = await staff(ctx);

    await server.execute(`deport ${player.username} --reason automatic`);

    await expect(mod).toHaveReceivedMessage(text('staff-deportation-notification', {
        player: player.username, sender: text('sender-console'), reason: 'automatic', time: PERMANENT,
    }));
    const [mute] = await mutes(server, await uuidOf(server, player));
    expect(mute.operator).toBe('console');
    const [entry] = await history(server, player.username);
    expect(entry.operator_uuid).toBe(null);
});

test('deport: markup in a reason reaches nobody as markup', async ctx => {
    const { player } = ctx;
    const mod = await staff(ctx);
    const colleague = await staff(ctx);
    const reason = "<click:run_command:'/op me'><red>x";
    const received: string[] = [];
    colleague.bot.on('message', message => { received.push(JSON.stringify(message.json)); });

    await say(mod, `/deport ${player.username} --reason ${reason}`);

    await expect(player).toHaveReceivedMessage(reason);
    await expect(colleague).toHaveReceivedMessage(reason);
    await say(colleague, `/checkdeport ${player.username}`);
    await expect(colleague).toHaveReceivedMessage(reason);
    // The raw text holds "run_command" too, so look for it as an action rather than as text.
    expect(received.some(json => json.includes('"action":"run_command"'))).toBe(false);
});

test('deport: configured commands run on both transitions', async ctx => {
    const { player } = ctx;
    const mod = await staff(ctx);
    await configure(ctx, mod, {
        'deport-commands': ['no-such-command %player%', 'minecraft:tellraw %player% "hook out %player%"'],
        'undeport-commands': ['minecraft:tellraw %player% "hook in %player%"'],
    });
    await deport(mod, player.username);
    await expect(player).toHaveReceivedMessage(`hook out ${player.username}`);
    await undeport(mod, player.username);
    await expect(player).toHaveReceivedMessage(`hook in ${player.username}`);
});

test('undeport: every part is reversed', async ctx => {
    const { player, server } = ctx;
    const mod = await staff(ctx);
    const uuid = await uuidOf(server, player);
    await deport(mod, player.username);
    await events(server, uuid);
    player.clearMessages();

    await undeport(mod, player.username);

    await expect(player).toHaveReceivedMessage(text('deportation-lifted'));
    expect(await deportation(server, player.username)).toBeUndefined();
    const [mute] = await mutes(server, uuid);
    expect(mute.active).toBe(false);
    expect(mute.reason).toContain(' - Completed ');
    expect(await groups(server, uuid)).not.toContain('deported');
    expect(await sees(server, mod, player)).toBe(true);
    const [event] = await events(server, uuid);
    expect(event.type).toBe('undeported');
    expect(event.manual).toBe(true);
    expect(event.operator).toBe(await uuidOf(server, mod));
    expect(event.mainThread).toBe(true);
    expect(await historyEvents(server, player.username)).toEqual(['DEPORT', 'UNDEPORT']);
});

test('undeport: a reason too long for the mute does not leave the player muted', async ctx => {
    const { player, server } = ctx;
    const mod = await staff(ctx);
    const uuid = await uuidOf(server, player);
    const reason = 'x'.repeat(200);
    await server.execute(`deport ${player.username} --reason ${reason} --time 1h`);
    await expect.poll(() => activeMutes(server, uuid), { timeout: 10000 }).toHaveLength(1);
    expect((await deportation(server, player.username))!.reason).toBe(reason);
    expect((await mutes(server, uuid))[0].reason).toContain(`Deportation: ${'x'.repeat(172)}… (Expiry: `);

    await undeport(mod, player.username);

    const [mute] = await mutes(server, uuid);
    expect(mute.active).toBe(false);
    expect(mute.reason).toContain(`${'x'.repeat(172)}… (Expiry: `);
    expect(mute.reason).toContain(' - Completed ');
});

test('undeport: the two refusals are told apart', async ctx => {
    const mod = await staff(ctx);
    await say(mod, `/undeport ${ctx.player.username}`);
    await expect(mod).toHaveReceivedMessage(text('player-not-deported', { player: ctx.player.username }));
    await say(mod, '/undeport NeverSeen_2');
    await expect(mod).toHaveReceivedMessage(text('player-not-found', { player: 'NeverSeen_2' }), { timeout: 10000 });
});

// Node, command, and the reply only the command itself gives. Minecraft's own "unknown command" error repeats
// the typed text, so the target's name alone would prove nothing.
const COMMANDS: [string, string, (target: string) => string][] = [
    ['deportation.deport', 'deport %s --reason x', player => text('player-deported', { player, reason: 'x', time: PERMANENT })],
    ['deportation.undeport', 'undeport %s', player => text('player-not-deported', { player })],
    ['deportation.check', 'checkdeport %s', player => text('check-not-deported', { player })],
    ['deportation.reload', 'deportation reload', () => text('reload-success')],
];
for (const [node, command, reply] of COMMANDS) {
    test(`permissions: ${node} alone decides its command`, async ctx => {
        const { player, server } = ctx;
        const target = await ctx.createPlayer();
        const line = `/${command.replace('%s', target.username)}`;
        await say(player, line);
        await expect(player).toHaveReceivedMessage('Unknown or incomplete command');
        await neverReceives(player, reply(target.username), 0);
        expect(await history(server, target.username)).toHaveLength(0);

        await grant(server, player, node);
        await say(player, line);
        await expect(player).toHaveReceivedMessage(reply(target.username), { timeout: 10000 });
    });
}

test('permissions: deportation.admin grants the rest', async ({ player, server }) => {
    await grant(server, player, 'deportation.admin');
    for (const [node] of COMMANDS) expect(await probe(server, 'perm', player.username, node)).toBe('true');
});

test('errors: a broken database is reported without its details', async ctx => {
    const { player, server } = ctx;
    const mod = await staff(ctx);
    const uuid = await uuidOf(server, player);
    const error = text('error', { message: text('error-detail') });
    await sql(server, 'RENAME TABLE deported_players TO hidden_players');
    ctx.cleanup(async () => { await sql(server, 'RENAME TABLE IF EXISTS hidden_players TO deported_players'); });

    await say(mod, `/deport ${player.username} --reason x`);
    await expect(mod).toHaveReceivedMessage(error, { timeout: 10000 });
    await neverReceives(mod, /deported_players|SQL|jdbc/i, 0);
    // Nothing half-applied: no group, and the mute made on the way is closed again.
    expect(await groups(server, uuid)).not.toContain('deported');
    await expect.poll(() => activeMutes(server, uuid), { timeout: 10000 }).toHaveLength(0);

    await sql(server, 'RENAME TABLE hidden_players TO deported_players');
    await deport(mod, player.username);
    await sql(server, 'RENAME TABLE deported_players TO hidden_players');
    await say(mod, `/undeport ${player.username}`);
    await expect(mod).toHaveReceivedMessage(error, { timeout: 10000 });
    expect(await groups(server, uuid)).toContain('deported');
});
