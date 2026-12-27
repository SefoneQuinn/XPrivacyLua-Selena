function after(hook, param)
    local res = param:getResult()
    if res == nil then
        return false
    end

    -- getSettingInt() hands back nil when the setting is not set and the app is not using
    -- defaults; setting nil as the result of an int method crashes the hooked app
    -- ("Hook returned null for a primitive return type"), so fall back instead.
    local fake = param:getSettingInt("hardware.gps.model.year", 2018)
    if fake == nil then
        fake = 2018
    end

    param:setResult(fake)
    return true, tostring(res), tostring(fake)
end
