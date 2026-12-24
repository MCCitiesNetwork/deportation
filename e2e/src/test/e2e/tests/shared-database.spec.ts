// Two servers on one database. The probe plays the other one, with the plugin's own storage code; what matters is
// that this server notices without a restart.
import { test, expect } from '@plugwright/runner';
import {
    ELSEWHERE, NOTICED, act, attempt, block, blockAt, changeElsewhere, changedTo, deport, deportElsewhere, deportation, deportedFor, drops, events,
    historyEvents, hold, leave, mutes, near, plot, pressDrop, put, releaseElsewhere, sees, staff, text, undeport, uuidOf,
} from '../support/deportation.js';

test('shared database: a player deported on the other server is restricted here', { timeout: 60000 }, async ctx => {
    const { player, server } = ctx;
    const mod = await staff(ctx);
    const local = await ctx.createPlayer();
    const [uuid, localUuid] = [await uuidOf(server, player), await uuidOf(server, local)];
    const at = await plot(server, player);
    await hold(player, 'emerald');
    await put(server, player, near(at), 'slime_block');
    await deport(mod, local.username, { time: '1h' });

    await deportElsewhere(ctx, uuid, player.username);

    await expect(player).toHaveReceivedMessage(deportedFor(ELSEWHERE), NOTICED);
    expect(await sees(server, mod, player)).toBe(false);
    pressDrop(player);
    await expect(player).toHaveReceivedMessage(text('cannot-drop-items'));
    expect(await drops(server, at)).toHaveLength(0);
    player.clearMessages();
    await attempt(player, player.bot.dig(blockAt(player, near(at)), true));
    expect(await block(server, near(at))).toBe('slime_block');
    // The other server did the shared work; doing it twice would double the history and the mute.
    expect(await historyEvents(server, player.username)).toEqual(['DEPORT']);
    expect(await mutes(server, uuid)).toHaveLength(0);

    const modUuid = await uuidOf(server, mod);
    await releaseElsewhere(server, uuid, modUuid);
    await expect(player).toHaveReceivedMessage(text('deportation-lifted'), NOTICED);
    expect(await sees(server, mod, player)).toBe(true);
    const seen = await events(server, uuid);
    expect(seen.map(event => event.type)).toEqual(['deported', 'undeported']);
    expect(seen[1].operator).toBe(modUuid);
    // The table was read at least twice by now, and what it says about a deportation made here is no news.
    expect(await events(server, localUuid)).toHaveLength(1);
});

test('shared database: a player deported elsewhere is restricted from the moment they arrive', { timeout: 60000 }, async ctx => {
    const { player, server } = ctx;
    const mod = await staff(ctx);
    const uuid = await uuidOf(server, player);
    const name = player.username;
    await leave(server, player);

    await deportElsewhere(ctx, uuid, name);
    await player.rejoin();

    expect(await sees(server, mod, player)).toBe(false);
});

test('shared database: staff here can lift a deportation made elsewhere at once', async ctx => {
    const { player, server } = ctx;
    const mod = await staff(ctx);
    const uuid = await uuidOf(server, player);
    await deportElsewhere(ctx, uuid, player.username);

    await undeport(mod, player.username);

    expect(await deportation(server, player.username)).toBeUndefined();
    expect((await events(server, uuid)).at(-1)!.type).toBe('undeported');
});

test('shared database: a change made elsewhere reaches the player here', { timeout: 60000 }, async ctx => {
    const { player, server } = ctx;
    const mod = await staff(ctx);
    const uuid = await uuidOf(server, player);
    await deport(mod, player.username, { time: '1h' });
    await events(server, uuid);

    await changeElsewhere(server, uuid, 'changed there');

    await expect(player).toHaveReceivedMessage(changedTo('changed there'), NOTICED);
    expect((await events(server, uuid)).map(event => event.update)).toEqual([true]);
});

test('shared database: a deportation without a mute is not acted on by mute', async ctx => {
    const { player, server } = ctx;
    const uuid = await uuidOf(server, player);
    await deportElsewhere(ctx, uuid, player.username);

    expect(await act(server, 'lift', uuid, 1, 'nobody')).toBe('MUTE_UNKNOWN []');

    expect(await deportation(server, player.username)).toBeDefined();
});
