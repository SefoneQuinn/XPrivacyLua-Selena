-- DRM restriction: "this device supports no DRM scheme".
--
-- This is the clean denial. An app that asks whether a scheme is supported takes its no-DRM path
-- instead of failing later inside a session, which is why it is the first hook of the group.

-- The usage report reads the second and third return values with checkjstring, so the old and new
-- values have to be handed over as strings: a boolean or a number there raises "bad argument: string
-- expected" from inside XReport.usage, after the value has already been replaced. nil stays nil, which
-- the report reads as "no value".
local function shown(value)
    if value == nil then
        return nil
    end
    if type(value) == "userdata" or type(value) == "table" then
        return "bytes"
    end
    return tostring(value)
end

function after(hook, param)
    local res = param:getResult()
    if res == nil or res == false then
        return false
    end

    param:setResult(false)
    return true, shown(res), "false"
end
