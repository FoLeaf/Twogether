"""Private Tianyi account management over the administrator's existing SSH channel."""
import argparse
import datetime
import json
import os
from pathlib import Path
import queue
import subprocess
import threading


class Admin:
    def __init__(self, args):
        self.args = args

    def call(self, route, **data):
        if route not in {'qr', 'poll', 'report', 'list', 'cancel', 'check', 'switch', 'replicate'}:
            raise ValueError('unknown operation')
        cmd = ['ssh', '-p', str(self.args.port), '-o', 'BatchMode=yes',
               '-o', 'IdentitiesOnly=yes', '-o', 'StrictHostKeyChecking=yes',
               '-o', 'ConnectTimeout=7', '-o', 'ServerAliveInterval=12',
               '-i', str(self.args.key), '--', self.args.host,
               'curl -sS --max-time 126 --unix-socket /var/lib/twogether-storage/publish.sock ' +
               'http://localhost/accounts/' + route + ('' if route in ('list','report') else ' --data-binary @-')]
        job = subprocess.run(cmd, input=json.dumps(data).encode(), capture_output=True, timeout=140,
                             creationflags=getattr(subprocess,'CREATE_NO_WINDOW',0))
        if job.returncode != 0:
            raise RuntimeError('无法连接管理通道，请检查 SSH 和存储服务')
        response = json.loads(job.stdout)
        if isinstance(response, dict) and 'error' in response:
            raise RuntimeError({
                'qr_expired':'二维码已过期，请重新扫码',
                'login_unavailable':'天翼登录服务暂不可用，请重试',
                'enrollment_failed':'新账号读写验证失败，原账号未切换',
                'switch_failed':'账号检查失败，未切换',
                'check_failed':'连接失败，请检查账号授权',
                'busy':'其他操作进行中，请稍后重试',
            }.get(response['error'],'操作失败，请重试'))
        return response


def date(t):
    if not t:
        return '未知'
    return datetime.datetime.fromtimestamp(t).strftime('%Y-%m-%d %H:%M')


class Accounts:
    def __init__(self, root, admin):
        self.root, self.admin = root, admin
        self.results = queue.SimpleQueue()
        self.scan_id = None
        self.busy = False
        self.records = {}
        root.title('靠近点 · 天翼账号')
        root.geometry('620x540')
        root.minsize(520,490)
        body = ttk.Frame(root,padding=20)
        body.pack(fill='both', expand=True)
        self.body = body
        self.choose=None
        self.top = ttk.Frame(body)
        self.top.pack(fill='x')
        ttk.Label(self.top, text='天翼云盘', font=('Microsoft YaHei UI',16,'bold')).pack(side='left')
        self.add = ttk.Button(self.top,text='扫码授权',command=self.start)
        self.add.pack(side='right')
        self.panel=ttk.Frame(body)
        self.panel.pack(fill='both',expand=True,pady=(12,0))
        self.msg=tk.StringVar()
        ttk.Label(body,textvariable=self.msg,wraplength=480).pack(fill='x',pady=6)
        self.root.after(100,self.process)
        self.auto_scan = getattr(admin.args, 'scan', False)
        self.refresh()

    def reset(self):
        for child in self.panel.winfo_children():
            child.destroy()
        self.photo=None

    def run(self, work, done):
        if self.busy:
            return
        self.busy=True
        self.add.state(['disabled'])
        def worker():
            try:
                self.results.put((done,work(),None))
            except RuntimeError as exc:
                self.results.put((None,None,str(exc)))
            except Exception:
                self.results.put((None,None,'请求失败，请重试'))
        threading.Thread(target=worker,daemon=True).start()

    def process(self):
        self.root.after(100,self.process)
        if not self.results.empty():
            cb,value,error=self.results.get()
            self.busy=False
            self.add.state(['!disabled'])
            if error:
                self.scan_id=None
                self.msg.set(error)
                self.display(list(self.records.values()))
            else:
                cb(value)

    def refresh(self, message=''):
        self.scan_id=None
        self.msg.set(message)
        def load():
            rows = self.admin.call('list')
            try:
                report = self.admin.call('report')
                open_issues = [i for i in report['incidents'] if not i['closed']]
                summary = f"双副本 {report['protected']}/{report['objects']}  ·  待同步 {report['pending']}"
                if report['stale']: summary += '  ·  巡检超时'
                if open_issues:
                    labels = {'renew':'续期失败','renew_check':'续期验证失败','directory':'目录异常','roundtrip':'读写异常','session':'会话异常','replication':'副本失败','replica_lag':'同步积压','no_write_route':'暂无可用账号','failover':'已切到备用账号','no_standby':'未准备备用账号'}
                    summary += '  ·  ' + '、'.join(dict.fromkeys(labels.get(i['kind'],'服务异常') for i in open_issues))
            except Exception:
                summary = '暂时无法读取巡检结果'
            return rows, summary
        def loaded(result):
            self.summary = result[1]
            self.display(result[0])
        self.run(load,loaded)

    def display(self, rows):
        self.reset()
        self.records={a['id']:a for a in rows}
        ttk.Label(self.panel, text=getattr(self,'summary',''), wraplength=530).pack(anchor='w',pady=5)
        self.table=ttk.Treeview(self.panel,columns=('account','active','status','copies'),show='headings',height=6)
        for key,text,width in [('account','账号',160),('active','新上传',85),('status','状态',118),('copies','文件数',65)]:
            self.table.heading(key,text=text)
            self.table.column(key,width=width,anchor='center')
        self.table.pack(fill='both',expand=True)
        states={'ok':'正常','reauthorize':'需要扫码','unavailable':'连接失败','persist_failed':'授权未保存'}
        for row in rows:
            self.table.insert('', 'end',iid=row['id'],values=(
                row['label'],'当前账号' if row['active'] else '—',states.get(row['health'],'待检查'),row['copies']))
        self.detail=tk.StringVar()
        ttk.Label(self.panel,textvariable=self.detail,justify='left').pack(anchor='w',pady=10)
        actions=ttk.Frame(self.panel)
        actions.pack(fill='x')
        self.switch=ttk.Button(actions,text='设为新上传账号',command=lambda:self.action('switch'))
        self.switch.pack(side='right')
        ttk.Button(actions,text='检查连接',command=lambda:self.action('check')).pack(side='right',padx=6)
        ttk.Button(actions,text='刷新',command=self.refresh).pack(side='left')
        self.table.bind('<<TreeviewSelect>>',self.select)
        if rows:
            self.table.selection_set(self.choose if self.choose in self.records else next((a['id'] for a in rows if a['active']),rows[0]['id']))
            self.choose=None
        if self.auto_scan:
            self.auto_scan=False
            self.root.after(10,self.start)

    def select(self,*args):
        keys=self.table.selection()
        if not keys:return
        a=self.records[keys[0]]
        self.detail.set('最近检查  '+date(a['checked'])+'\n访问令牌到期  '+date(a['expires'])+
                        '\n最近续期  '+date(a['renewed']))
        self.switch.state(['disabled'] if a['active'] else ['!disabled'])

    def action(self,route):
        if self.busy or not self.table.selection():return
        ident=self.table.selection()[0]
        if route=='switch' and not messagebox.askyesno('更换存储账号',
                '后续文件上传到 '+self.records[ident]['label']+'？已有文件保留在原账号。',parent=self.root):
            return
        self.msg.set('正在验证账号…')
        self.run(lambda:self.admin.call(route,id=ident),lambda _:self.refresh(
            '新上传账号已切换' if route=='switch' else '连接正常'))

    def start(self):
        self.scan_id=None
        self.reset()
        self.msg.set('正在获取二维码…')
        self.run(lambda:self.admin.call('qr'),self.show_code)

    def show_code(self,data):
        self.scan_id=data['id']
        self.photo=tk.PhotoImage(data=data['png'],format='png')
        ttk.Label(self.panel,image=self.photo).pack(pady=6)
        ttk.Button(self.panel,text='取消',command=self.cancel).pack()
        self.msg.set('请用天翼云盘 App 扫码并确认')
        self.root.after(2600,lambda:self.poll(data['id']))

    def cancel(self):
        if not self.scan_id or self.busy:return
        ident=self.scan_id
        self.scan_id=None
        self.run(lambda:self.admin.call('cancel',id=ident),lambda _:self.refresh())

    def poll(self,ident):
        if self.scan_id!=ident:return
        def handle(data):
            state=data['state']
            if state=='added':
                self.choose=data['id']
                self.refresh('授权已保存，读写验证通过。可选中该账号切换新上传。')
                return
            if state in ('cancelled','expired'):
                self.refresh('扫码已取消或过期')
                return
            if state=='confirm':self.msg.set('请在手机上确认，随后将验证网盘读写')
            self.root.after(2600,lambda:self.poll(ident))
        self.run(lambda:self.admin.call('poll',id=ident),handle)


if __name__=='__main__':
    parser=argparse.ArgumentParser()
    parser.add_argument('--host',required=True)
    parser.add_argument('--key',type=Path,required=True)
    parser.add_argument('--port',type=int,default=22)
    parser.add_argument('--report',action='store_true')
    parser.add_argument('--list',action='store_true')
    parser.add_argument('--scan',action='store_true')
    parser.add_argument('--copy',nargs=2,metavar=('OBJECT_ID','DESTINATION_ID'))
    args=parser.parse_args()
    admin=Admin(args)
    if args.report:
        print(json.dumps(admin.call('report'),ensure_ascii=False))
    elif args.list:
        print(json.dumps(admin.call('list'),ensure_ascii=False))
    elif args.copy:
        print(admin.call('replicate',object=args.copy[0],id=args.copy[1])['state'])
    else:
        import tkinter as tk
        from tkinter import ttk, messagebox
        root=tk.Tk()
        Accounts(root,admin)
        root.mainloop()
