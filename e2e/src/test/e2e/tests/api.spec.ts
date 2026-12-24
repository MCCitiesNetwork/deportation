// What another plugin sees through DeportationApi and does through DeportationActions, looked up in Bukkit's services manager like any plugin would.
import { test, expect } from '@plugwright/runner';
import {
    act, activeMutes, amend, changedTo, deport, deportation, deportedFor, events, groups, history, historyEvents, leave,
    mutes, neverReceives, probe, sees, staff, text, undeport, uuidOf,
} from '../support/deportation.js';

const api = async (server: Parameters<typeof probe>[0], uuid: string) => JSON.parse(await probe(server, 'api', uuid));

test('api: a deportation, its change to permanent and its end, asked off the main thread', async ctx => {
    const { player, server } = ctx;
    const mod = await staff(ctx);
    const uuid = await uuidOf(server, player);
    expect(await api(server, uuid)).toEqual({ deported: false });

    await deport(mod, player.username, { reason: 'griefing', time: '1h' });
    const timed = await api(server, uuid);
    expect(timed).toMatchObject({ deported: true, playerName: player.username, reason: 'griefing', permanent: false });
    expect(Date.parse(timed.releaseAt) - Date.now()).toBeGreaterThan(59 * 60 * 1000);

    await amend(mod, player.username, { reason: 'worse' });
    expect(await api(server, uuid)).toMatchObject({ deported: true, reason: 'worse', permanent: true });

    await undeport(mod, player.username);
    expect(await api(server, uuid)).toEqual({ deported: false });
});

test('actions: a change reaches the row, the mute, the player and the event, and nothing else', async ctx => {
    const { player, server } = ctx;
    const mod = await staff(ctx);
    const [uuid, modUuid] = [await uuidOf(server, player), await uuidOf(server, mod)];
    await deport(mod, player.username, { reason: 'griefing', time: '1h' });
    const before = (await deportation(server, player.username))!;
    const [{ id }] = await activeMutes(server, uuid);
    await events(server, uuid);
    player.clearMessages();

    expect(await act(server, 'change', uuid, id, modUuid, 'same', 'griefing the spawn')).toBe('DONE []');

    expect(await api(server, uuid)).toMatchObject({ deported: true, reason: 'griefing the spawn', permanent: false });
    const row = (await deportation(server, player.username))!;
    expect(row.time_to_release).toBe(before.time_to_release);
    await expect(player).toHaveReceivedMessage(changedTo('griefing the spawn'));
    await neverReceives(player, deportedFor('griefing the spawn'), 0);
    expect((await mutes(server, uuid)).map(mute => [mute.id, mute.active])).toEqual([[id, true]]);
    expect((await mutes(server, uuid))[0].reason).toContain('Deportation: griefing the spawn (Expiry: 2');
    const [event] = await events(server, uuid);
    expect([event.type, event.update, event.mainThread]).toEqual(['deported', true, true]);
    expect((await history(server, player.username)).map(entry => [entry.event_type, entry.operator_uuid]))
        .toEqual([['DEPORT', modUuid], ['AMEND', modUuid]]);

    expect(await act(server, 'change', uuid, id, modUuid, 'permanent')).toBe('DONE []');
    expect((await mutes(server, uuid))[0]).toMatchObject({ permanent: true, reason: 'Deportation: griefing the spawn (Expiry: None)' });

    // Asked again, it is already so.
    expect(await act(server, 'change', uuid, id, modUuid, 'permanent')).toBe('DONE []');
    expect(await historyEvents(server, player.username)).toEqual(['DEPORT', 'AMEND', 'AMEND']);
});

test('actions: a lift reverses every part, for an operator without an account', async ctx => {
    const { player, server } = ctx;
    const mod = await staff(ctx);
    const uuid = await uuidOf(server, player);
    await deport(mod, player.username);
    const [{ id }] = await activeMutes(server, uuid);
    await events(server, uuid);

    expect(await act(server, 'lift', uuid, id, 'nobody')).toBe('DONE []');

    expect(await api(server, uuid)).toEqual({ deported: false });
    await expect(player).toHaveReceivedMessage(text('deportation-lifted'));
    expect(await activeMutes(server, uuid)).toHaveLength(0);
    expect(await groups(server, uuid)).not.toContain('deported');
    expect(await sees(server, mod, player)).toBe(true);
    const [event] = await events(server, uuid);
    expect([event.type, event.manual, event.operator ?? null]).toEqual(['undeported', true, null]);
    expect((await history(server, player.username)).at(-1)).toMatchObject({ event_type: 'UNDEPORT', operator_uuid: null });
    expect(await act(server, 'lift', uuid, id, 'nobody')).toBe('NOT_DEPORTED []');
});

test('actions: an old mute does not touch a newer deportation', async ctx => {
    const { player, server } = ctx;
    const mod = await staff(ctx);
    const uuid = await uuidOf(server, player);
    await deport(mod, player.username, { reason: 'old' });
    const [{ id: old }] = await activeMutes(server, uuid);
    await undeport(mod, player.username);
    await deport(mod, player.username, { reason: 'new' });

    expect(await act(server, 'lift', uuid, old, 'nobody')).toBe('OTHER_DEPORTATION []');
    expect(await act(server, 'change', uuid, old, 'nobody', 'same', 'mistaken')).toBe('OTHER_DEPORTATION []');

    expect(await api(server, uuid)).toMatchObject({ deported: true, reason: 'new' });
    expect(await activeMutes(server, uuid)).toHaveLength(1);
});

test('actions: a mute that staff ended is not replaced, and the deportation can still be lifted', async ctx => {
    const { player, server } = ctx;
    const mod = await staff(ctx);
    const uuid = await uuidOf(server, player);
    await deport(mod, player.username);
    const [{ id }] = await activeMutes(server, uuid);
    await probe(server, 'undo', id);

    expect(await act(server, 'change', uuid, id, 'nobody', 'same', 'other')).toBe('MUTE_NOT_ACTIVE []');
    expect(await mutes(server, uuid)).toHaveLength(1);

    expect(await act(server, 'lift', uuid, id, 'nobody')).toBe('DONE []');
    expect(await api(server, uuid)).toEqual({ deported: false });
});

test('actions: an offline player can be acted on', { timeout: 60000 }, async ctx => {
    const { player, server } = ctx;
    const mod = await staff(ctx);
    const uuid = await uuidOf(server, player);
    await deport(mod, player.username);
    const [{ id }] = await activeMutes(server, uuid);
    await leave(server, player);

    expect(await act(server, 'change', uuid, id, 'nobody', 7200, 'while away')).toBe('DONE []');
    expect(await api(server, uuid)).toMatchObject({ reason: 'while away', permanent: false });
    expect(await act(server, 'lift', uuid, id, 'nobody')).toBe('DONE []');

    await player.rejoin();
    expect(await sees(server, mod, player)).toBe(true);
});
