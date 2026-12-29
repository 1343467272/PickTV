-- 一起看（watchparty）PeekPro 同步辅助脚本
-- 由 watchparty-node 安装到 PeekPro 的 scripts 目录。
-- 职责：
--   1) 以约 0.5s 节流把 time-pos / pause / speed / duration / eof 写入 status_file
--   2) 每 0.25s 轮询 cmd_file，应用 play / seekMs / speed 命令（由服务的驱动模块写入）
-- 配置：script-opts/watchparty_party.conf（status_file=...  cmd_file=...）
local mp = require('mp')
local utils = require('mp.utils')

local options = { status_file = '', cmd_file = '' }
mp.options.read_options(options, 'watchparty_party')

local status_file = options.status_file
local cmd_file = options.cmd_file
local last_status_version = 0
local last_cmd_version = nil
local dirty = true
local last_pause = nil
local last_speed = nil
local last_eof = nil

local function file_exists(path)
    local file = io.open(path, 'rb')
    if file then file:close() return true end
    return false
end

local function read_json(path)
    if type(path) ~= 'string' or path == '' or not file_exists(path) then return nil end
    local file = io.open(path, 'rb')
    if not file then return nil end
    local raw = file:read('*a')
    file:close()
    local ok, data = pcall(utils.parse_json, raw)
    if ok and type(data) == 'table' then return data end
    return nil
end

local function write_json(path, obj)
    if type(path) ~= 'string' or path == '' then return end
    local ok, payload = pcall(utils.format_json, obj)
    if not ok or type(payload) ~= 'string' then return end
    local temp = path .. '.tmp'
    local file = io.open(temp, 'wb')
    if not file then return end
    file:write(payload)
    file:close()
    os.remove(path)
    os.rename(temp, path)
end

local function current_status()
    local pos = mp.get_property_number('time-pos') or 0
    local dur = mp.get_property_number('duration') or 0
    local playing = not mp.get_property_bool('pause')
    local speed = mp.get_property_number('speed') or 1
    local eof = mp.get_property_bool('eof-reached')
    local path = mp.get_property('path') or ''
    local title = mp.get_property('media-title') or ''
    return {
        version = last_status_version + 1,
        path = path,
        title = title,
        playing = playing,
        positionMs = math.floor(pos * 1000),
        durationMs = math.floor(dur * 1000),
        speed = speed,
        eof = eof,
        updatedAt = os.time() * 1000,
    }
end

local function emit_status()
    if status_file == '' then return end
    local status = current_status()
    -- 仅在值变化（或周期脏标记）时落盘，避免无意义写入
    if dirty or (last_pause ~= status.playing) or (last_speed ~= status.speed) or (last_eof ~= status.eof)
        or (status.positionMs % 1000 < 250) then
        write_json(status_file, status)
        last_status_version = status.version
        last_pause = status.playing
        last_speed = status.speed
        last_eof = status.eof
        dirty = false
    end
end

local function apply_commands()
    if cmd_file == '' then return end
    local cmd = read_json(cmd_file)
    if not cmd or type(cmd) ~= 'table' or cmd.version == nil then return end
    if last_cmd_version ~= nil and cmd.version == last_cmd_version then return end
    last_cmd_version = cmd.version

    if cmd.play ~= nil and cmd.play ~= (not mp.get_property_bool('pause')) then
        mp.set_property_bool('pause', not cmd.play)
    end
    if cmd.seekMs ~= nil then
        mp.command('seek ' .. tostring(cmd.seekMs / 1000) .. ' absolute')
    end
    if cmd.speed ~= nil then
        mp.set_property_number('speed', cmd.speed)
    end
    dirty = true
end

local timer = mp.add_periodic_timer(0.25, function()
    apply_commands()
    emit_status()
end)

mp.register_event('file-loaded', function()
    last_pause = nil
    last_speed = nil
    last_eof = nil
    dirty = true
end)

mp.register_event('end-file', function(event)
    if event and event.reason == 'eof' then
        dirty = true
        emit_status()
    end
end)

-- mpv 属性变化时标记脏，由周期计时器统一落盘
mp.observe_property('pause', 'bool', function() dirty = true end)
mp.observe_property('speed', 'number', function() dirty = true end)
mp.observe_property('eof-reached', 'bool', function() dirty = true end)
mp.observe_property('duration', 'number', function() dirty = true end)

mp.set_property_bool('user-data/peekpro/party-sync-active', true)