function after(hook, param)
    local res = param:interceptLocalHost()
    if res ~= nil then
        param:setResult(res)
        return true
    end

    return false
end
