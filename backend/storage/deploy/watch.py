"""Read-only hourly status check. Store only event IDs and de-duplication state locally."""
import argparse
import json
import os
from pathlib import Path
import subprocess
import time

from accounts import Admin


def changes(data, old):
    messages = []
    epoch = data['since']
    if old.get('epoch') != epoch:
        if 'epoch' in old:
            messages.append('monitor_history_reset')
        old = {}
    if old.get('offline'):
        messages.append('admin_route_recovered')
    if data['stale'] != old.get('stale', False):
        messages.append('probe_stale' if data['stale'] else 'probe_fresh')
    seen, open_now = old.get('seen', 0), []
    previously_open = old.get('open', [])
    for issue in data['incidents']:
        number = issue['id']
        if not issue['closed']:
            open_now.append(number)
        if number > old.get('seen', 0) or (number in previously_open and issue['closed']):
            messages.append(issue)
        seen = max(seen, number)
    for number in previously_open:
        if number not in open_now and not any(i['id'] == number for i in data['incidents']):
            messages.append({'resolved':number})
    marks = list(old.get('marks', []))
    for day in (1, 7, 30):
        if data['now'] - epoch >= day*86400 and day not in marks:
            marks.append(day)
            messages.append({'observationDays':day})
    for item in data['last30d']:
        label = 'automatic_renewal_account_' + str(item['account'])
        if item['kind'] == 'renew' and item['passed'] and label not in marks:
            messages.append(label)
            marks.append(label)
    if old.get('started') and data['now'] - old['started'] > 7200:
        messages.append('hourly_check_gap')
    return messages, dict(epoch=epoch, started=data['now'], marks=marks, seen=seen,
                          open=open_now, stale=data['stale'], offline=False)


def main():
    p = argparse.ArgumentParser()
    p.add_argument('--host',required=True)
    p.add_argument('--key',type=Path,required=True)
    p.add_argument('--port',type=int,default=22)
    p.add_argument('--state',type=Path,required=True)
    args = p.parse_args()
    path = args.state
    previous = json.loads(path.read_text()) if path.is_file() else {}
    for attempt in range(2):
        try:
            data = Admin(args).call('report')
            messages, state = changes(data,previous)
            break
        except (RuntimeError, OSError, ValueError, KeyError, subprocess.TimeoutExpired):
            if attempt == 0:
                time.sleep(5)
                continue
            messages = [] if previous.get('offline') else ['admin_route_unreachable']
            state = dict(previous,offline=True)
            data = {}
    path.parent.mkdir(parents=True,exist_ok=True)
    tmp = path.with_suffix('.next')
    tmp.write_text(json.dumps(state),encoding='ascii')
    os.replace(tmp,path)
    print(json.dumps({'events':messages,'report':data} if messages else {'events':[]}))


if __name__ == '__main__':
    main()
