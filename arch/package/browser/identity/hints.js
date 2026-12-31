// The script view of the two headers set in rules.json. Absent on plain HTTP.
{
  const phone = { mobile: true, platform: "Android" }
  const data = globalThis.NavigatorUAData?.prototype
  if (data) {
    for (const [name, value] of Object.entries(phone))
      Object.defineProperty(data, name, { get: () => value, enumerable: true, configurable: true })
    const { toJSON, getHighEntropyValues } = data
    data.toJSON = function () {
      return { ...toJSON.call(this), ...phone }
    }
    data.getHighEntropyValues = function (hints) {
      return getHighEntropyValues.call(this, hints).then((values) => ({ ...values, ...phone }))
    }
  }
}
