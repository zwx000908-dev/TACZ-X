-- Type 38 Arisaka Bolt-Action Rifle State Machine
-- Supports 5-round stripper clip empty reload (iron sights), single-round tactical/scoped reload,
-- manual bolt cycling with shell ejection, and cocking knob (hammer) state tracking.
local default = require("tacz_manual_action_state_machine")
local STATIC_TRACK_LINE = default.STATIC_TRACK_LINE
local GUN_KICK_TRACK_LINE = default.GUN_KICK_TRACK_LINE
local MAIN_TRACK = default.MAIN_TRACK
local main_track_states = default.main_track_states

local function increment(obj)
    obj.value = obj.value + 1
    return obj.value - 1
end
local HAMMER_TRACK = increment(default.static_track_top)

local idle_state = setmetatable({}, {__index = main_track_states.idle})
local gun_kick_state = setmetatable({}, {__index = default.gun_kick_state})
local bolt_state = setmetatable({}, {__index = main_track_states.bolt})

function bolt_state.entry(this, context)
    context:stopAnimation(context:getTrack(STATIC_TRACK_LINE, HAMMER_TRACK))
    return main_track_states.bolt.entry(this, context)
end

local reload_state = {
    need_ammo = 0,
    loaded_ammo = 0,
    was_empty = false
}

local function get_ejection_time(context)
    local ejection_time = context:getStateMachineParams().intro_shell_ejecting_time
    if (ejection_time) then
        ejection_time = ejection_time * 1000
    else
        ejection_time = 0
    end
    return ejection_time
end

local function isNoAmmo(context)
    return (not context:hasBulletInBarrel()) and (context:getAmmoCount() <= 0)
end

function gun_kick_state.transition(this, context, input)
    if (input == INPUT_SHOOT) then
        local track = context:findIdleTrack(GUN_KICK_TRACK_LINE, false)
        if (context:getAttachment("SCOPE") == "tacz:empty") then
            context:runAnimation("shoot", track, true, PLAY_ONCE_STOP, 0)
        else
            context:runAnimation("shoot_scope", track, true, PLAY_ONCE_STOP, 0)
        end
    end
    return nil
end

function idle_state.transition(this, context, input)
    if (input == INPUT_RELOAD) then
        if (context:getAttachment("SCOPE") == "tacz:empty" and isNoAmmo(context)) then
            context:stopAnimation(context:getTrack(STATIC_TRACK_LINE, HAMMER_TRACK))
            idle_state.timestamp = context:getCurrentTimestamp()
            idle_state.ejection_time = get_ejection_time(context)
            context:runAnimation("reload_empty_clip", context:getTrack(STATIC_TRACK_LINE, MAIN_TRACK), false, PLAY_ONCE_STOP, 0.2)
            return this.main_track_states.idle
        end
        return this.main_track_states.reload
    end
    if (input == INPUT_BOLT) then
        context:stopAnimation(context:getTrack(STATIC_TRACK_LINE, HAMMER_TRACK))
        if (context:getAttachment("SCOPE") ~= "tacz:empty") then
            context:runAnimation("bolt_scope", context:getTrack(STATIC_TRACK_LINE, MAIN_TRACK), false, PLAY_ONCE_STOP, 0.05)
        else
            context:runAnimation("bolt", context:getTrack(STATIC_TRACK_LINE, MAIN_TRACK), false, PLAY_ONCE_STOP, 0.05)
        end
        return this.main_track_states.bolt
    end
    if (input == INPUT_SHOOT) then
        context:runAnimation("static_hammer", context:getTrack(STATIC_TRACK_LINE, HAMMER_TRACK), false, LOOP, 0)
    end
    return main_track_states.idle.transition(this, context, input)
end

function idle_state.update(this, context)
    if (isNoAmmo(context) and context:isStopped(context:getTrack(STATIC_TRACK_LINE, MAIN_TRACK))) then
        context:runAnimation("static_hammer", context:getTrack(STATIC_TRACK_LINE, HAMMER_TRACK), false, LOOP, 0)
    end
    if (idle_state.timestamp ~= nil) then
        if (idle_state.timestamp ~= -1 and context:getCurrentTimestamp() - idle_state.timestamp > idle_state.ejection_time) then
            context:popShellFrom(0)
            idle_state.timestamp = -1
        end
    end
end

function reload_state.entry(this, context, input)
    local state = this.main_track_states.reload

    state.need_ammo = context:getMaxAmmoCount() - context:getAmmoCount()
    state.loaded_ammo = 0
    state.was_empty = isNoAmmo(context)

    if (state.was_empty) then
        state.need_ammo = state.need_ammo + 1
        context:runAnimation("reload_intro_empty", context:getTrack(STATIC_TRACK_LINE, MAIN_TRACK), false, PLAY_ONCE_HOLD, 0.2)
        idle_state.timestamp = context:getCurrentTimestamp()
        idle_state.ejection_time = get_ejection_time(context)
    else
        context:runAnimation("reload_intro", context:getTrack(STATIC_TRACK_LINE, MAIN_TRACK), false, PLAY_ONCE_HOLD, 0.2)
    end
end

function reload_state.update(this, context)
    local state = this.main_track_states.reload
    if (state.was_empty) then
        context:runAnimation("static_hammer", context:getTrack(STATIC_TRACK_LINE, HAMMER_TRACK), false, LOOP, 0)
    end
    if (state.loaded_ammo > state.need_ammo or not context:hasAmmoToConsume()) then
        state.was_empty = false
        context:trigger(this.INPUT_RELOAD_RETREAT)
    else
        local track = context:getTrack(STATIC_TRACK_LINE, MAIN_TRACK)
        if (context:isHolding(track)) then
            context:runAnimation("reload_loop", track, false, PLAY_ONCE_HOLD, 0)
            state.loaded_ammo = state.loaded_ammo + 1
        end
    end
    if (idle_state.timestamp ~= nil) then
        if (idle_state.timestamp ~= -1 and context:getCurrentTimestamp() - idle_state.timestamp > idle_state.ejection_time) then
            context:popShellFrom(0)
            idle_state.timestamp = -1
        end
    end
end

function reload_state.transition(this, context, input)
    if (input == this.INPUT_RELOAD_RETREAT or input == INPUT_CANCEL_RELOAD) then
        context:stopAnimation(context:getTrack(STATIC_TRACK_LINE, HAMMER_TRACK))
        context:runAnimation("reload_end", context:getTrack(STATIC_TRACK_LINE, MAIN_TRACK), false, PLAY_ONCE_STOP, 0.2)
        return this.main_track_states.idle
    end
    return this.main_track_states.idle.transition(this, context, input)
end

local M = setmetatable({
    main_track_states = setmetatable({
        idle = idle_state,
        reload = reload_state,
        bolt = bolt_state
    }, {__index = main_track_states}),
    INPUT_RELOAD_RETREAT = "reload_retreat",
    gun_kick_state = gun_kick_state
}, {__index = default})

function M:initialize(context)
    default.initialize(self, context)
    self.main_track_states.reload.need_ammo = 0
    self.main_track_states.reload.loaded_ammo = 0
    self.main_track_states.reload.was_empty = false
    if (isNoAmmo(context)) then
        context:runAnimation("static_hammer", context:getTrack(STATIC_TRACK_LINE, HAMMER_TRACK), false, LOOP, 0)
    end
end

return M
