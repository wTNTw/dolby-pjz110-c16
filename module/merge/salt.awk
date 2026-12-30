# Only the nine reviewed additions to the pinned PJZ110 XML. Preserve every other line.
BEGIN {
    attr["pause-noise-list"] = "null"
    attr["adaptation-app-hires"] = "1"
    attr["audio-boost-apps"] = "{\"TPDecoder\":\"0\",\"NewPlayer_Decod\":\"2\"}"
    attr["audio-boost-3rdUX"] = "2"
    attr["audiotrack-fade-list"] = "7"
    attr["media-control-historyplayinfo-whitelist"] = "null"
    attr["spatializer-whitelist"] = "null"
    attr["mss-whitelist"] = "3"
    attr["detect-activity-app"] = "null"
}
index($0, "<name>com.salt.music</name>") { exit 1 }
/^    <\/[A-Za-z0-9_-]+>$/ {
    section = substr($0, 7, length($0)-7)
    if (section in attr) {
        printf "\n        <name>com.salt.music</name>\n        <attribute>%s</attribute>\n\n", attr[section]
        delete attr[section]
        count++
    }
}
{ print }
END { if (count != 9) exit 1 }
