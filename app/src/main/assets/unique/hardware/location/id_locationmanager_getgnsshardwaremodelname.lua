function after(hook, param)
    local res = param:getResult()
    if res == nil then
        return false
    end

    local fake = param:getSetting("hardware.gps.model.name", "gpsOneXTRA")
    if fake == nil then
        fake = "gpsOneXTRA"
    end

    param:setResult(fake)
    return true, res, fake
end
