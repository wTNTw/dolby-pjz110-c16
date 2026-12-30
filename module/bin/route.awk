# Parse active mixer tracks only. Do not emit addresses, peer names, app IDs or raw dumps.
# Only claim a match for an enabled, unsuspended DAP on the bus or all active media sessions on the same output.
function finish(   k) {
    if (!output || !running || !media || io<=0) return
    outputs++
    game512=(games==1 && gameFmt=="5.1.2" && gameHz==48000)
    if (gameSession && game512 && gameSid==gameSession && (isMixer || isSpatThread)) gameHit=1
    gameLayout=(games==1 ? gameFmt : games>1 ? "mixed" : "")
    gameDelay=(games==1 ? gameMs : 0)
    gameRate=(games==1 ? gameHz : 0)
    latency=(count==1 ? trackLatency : 0)
    allDap=1
    for (k in playing) if (!sessionDap[k]) allDap=0
    if (dap || allDap) matched++
    if (isSpatThread && layout=="2.0" && count==1 && !dap && !threadSpatFx && !gameDap && !sessionGame[only] && !speakerFx && !sessionFx[only])
        target=(sessionDap[only] ? -only : only)
    if (threadSpatFx) spatFx=1
    if (isSpatThread && threadSpatFx) spatMatched++
    if (voiceFx) hasVoice=1
    if (speakerFx) nativeFx=1
    if (gameDap) hasGameDap=1
    for (k in playing) if (sessionGame[k]) hasGameDap=1
    for (k in playing) if (sessionFx[k]) nativeFx=1
    lastLayout=layout; lastInput=inputRate; lastRenderer=renderer
    lastMixer=isMixer; last=io; lastRate=rate; lastSpatThread=isSpatThread
}
function clear(   k) {
    games=gameUsage=trackLatency=count=only=0
    for (k in sessionDap) delete sessionDap[k]
    for (k in playing) delete playing[k]
    for (k in sessionFx) delete sessionFx[k]
    for (k in sessionGame) delete sessionGame[k]
    layout=renderer=""; inputRate=0
    media=running=io=voiceFx=dap=speakerFx=gameDap=rate=tracks=enabled=isSpatThread=threadSpatFx=0
}
# NuPlayer exposes codec and session within a Client block. Never infer IMS from PCM.
candidate && /^ *Client *$/ {encoded=0; next}
candidate && /mime\(audio\/(ac4|ac-4|eac3|eac3-joc|ac3)\)/ {encoded=1; next}
candidate && encoded && /session Id\([0-9]+\)/ {
    sub(/^.*session Id\(/,""); blocked[$0+0]=1; next
}
candidate && /^PLAYER_OK$/ {playerOK=1; encoded=0; next}
/^Output thread / {finish(); clear(); output=1; seen=1; isMixer=($0 ~ /type 0 \(MIXER\)/); isSpatThread=($0 ~ /type 7 \(SPATIALIZER\)/); next}
/^(Input thread |Record thread |- |Thread dump|AudioFlinger dump)/ {finish(); clear(); output=0; next}
!output {next}
/^  I\/O handle: [0-9]/ {io=$3+0; next}
/^  Standby:/ {running=($2=="no"); next}
/^  Sample rate:/ {rate=$3+0; next}
/^  [0-9]+ Tracks/ {tracks=1; next}
/^  [0-9]+ Effect Chains/ {tracks=0; next}
tracks {
    line=$0
    gsub(/\/[ \t]+/, "/", line)
    n=split(line, f)
    for (j=2;j<=4 && j+9<=n;j++) {
        if (f[j]=="yes" && f[j+2]~/^[0-9]+$/ && f[j+2]>0 && f[j+9]=="3") {
            if (candidate && f[j+10]!="1") unsafeUsage=1
            gameUsage=(tolower(f[j+10])=="e" || f[j+10]=="14")
            trackLatency=0
            if (f[j+26]~/^[0-9]+[.][0-9]+$/ && f[j+27]~/^[tk]$/) trackLatency=f[j+26]+0
            count++; only=f[j+2]+0
            playing[f[j+2]+0]=1
            mask=toupper(f[j+7])
            sub(/^0X/, "", mask); sub(/^0+/, "", mask)
            fmt=(mask=="3" ? "2.0" : mask=="3F" || mask=="60F" ? "5.1" : mask=="63F" ? "7.1" : mask=="C003F" ? "5.1.2" : mask=="2D03F" ? "5.1.4" : mask=="C063F" ? "7.1.2" : mask=="2D63F" ? "7.1.4" : "other")
            if (gameUsage) {
                games++; gameSid=only; gameFmt=fmt; gameHz=f[j+8]+0; gameMs=trackLatency
            }
            if (!media) { layout=fmt; inputRate=f[j+8]+0 }
            else {
                if (layout!=fmt) layout="mixed"
                if (inputRate!=f[j+8]+0) inputRate=0
            }
            media=1
            break
        }
    }
    next
}
/^[ \t]+Effect ID [0-9]+:$/ {enabled=0; next}
/Session State Registered Internal Enabled Suspended/ {
    if ((getline)>0) {
        sid=$1+0
        enabled=($1~/^-?[0-9]+$/ && $2+0==3 && $3=="y" && $5=="y" && $6=="n")
    }
    next
}
/Session State Registered Enabled Suspended/ {
    if ((getline)>0) {
        sid=$1+0
        enabled=($1~/^-?[0-9]+$/ && $2+0==3 && $3=="y" && $4=="y" && $5=="n")
    }
    next
}
enabled && sid==0 && /64a0f614-7fa4-48b8-b081-d59dc954616f/ {voiceFx=1}
enabled && (/- name: DAP[ \t]*$/ || /9d4921da-8225-4f29-aefa-39537a04bcaa/) {if (sid==0) dap=1; else sessionDap[sid]=1}
enabled && (/- name: (GameDAP|DAP_game)[ \t]*$/ || /3783c334-d3a0-4d13-874f-0032e5fb80e2/) {
    if (sid==0) gameDap=1
    else sessionGame[sid]=1
}
enabled && (/- name: Oplus Spatializer Effect[ \t]*$/ || /ccd4cf09-a79d-46c2-9aae-06a1698d6c8f/ || /de4d6aaf-4e9d-473d-8168-4ce92d50a637/) && (sid==0 || (sid==-1 && isSpatThread) || (sid in playing)) {
    threadSpatFx=1
    renderer=($0 ~ /ccd4cf09-a79d-46c2-9aae-06a1698d6c8f/ ? "dolby" : "oplus")
}
enabled && (/- name: SpkEq Native IIR[ \t]*$/ || /e5a71301-5b2e-11ef-8a01-0242ac130002/) {
    if (sid==0) speakerFx=1
    else sessionFx[sid]=1
}
END {
    finish()
    if (gameSession) {print (outputs==1 && gameHit ? 1 : 0); exit}
    if (candidate) {printf "%.0f\n", (outputs==1 && (!guard || playerOK) && !blocked[target<0 ? -target : target] && !unsafeUsage ? target+0 : 0); exit}
    result=(!seen || outputs>1 ? "unknown" : !outputs ? "idle" : matched ? "attached" : spatMatched ? "spatializer" : "missing")
    printf "{\"dap\":\"%s\",\"io\":%d,\"rate\":%d,\"vqe\":%d,\"spkeq\":%d,\"gamedap\":%d,\"spat\":%d,\"spatThread\":%d,\"mixer\":%d,\"layout\":\"%s\",\"trackRate\":%d,\"renderer\":\"%s\",\"game512\":%d,\"trackLatencyMs\":%.2f,\"gameLayout\":\"%s\",\"gameRate\":%d,\"gameLatencyMs\":%.2f}\n",result,(outputs==1?last:0),(outputs==1?lastRate:0),(outputs==1?hasVoice+0:0),(outputs==1?nativeFx:0),(outputs==1?hasGameDap:0),(outputs==1?spatFx:0),(outputs==1?lastSpatThread:0),(outputs==1?lastMixer:0),(outputs==1?lastLayout:""),(outputs==1?lastInput:0),(outputs==1?lastRenderer:""),(outputs==1?game512:0),(outputs==1?latency:0),(outputs==1?gameLayout:""),(outputs==1?gameRate:0),(outputs==1?gameDelay:0)
}
