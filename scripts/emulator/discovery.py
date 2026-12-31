"""ANDROID_SERIAL=emulator-5554 python scripts/emulator/discovery.py OUTPUT

Start with a freshly installed fixture APK and empty app data, as for main_tabs.
"""

import argparse
import json
import os
import threading
import time
from pathlib import Path
from urllib.parse import parse_qs, urlsplit

from device import PACKAGE, Device, FlowError, adb, bounds, wait_for
from fake_site import PORT, load, make_post
from flows import sign_in
from main_tabs import TabSite, home, profile, settings, swipe_page
from telegram_probe import check, observe


class DiscoverySite(TabSite):
    def __init__(self):
        super().__init__()
        self.searches = []
        self.release = threading.Event()
        self.old_answered = threading.Event()
        self.privacy_pending = threading.Event()
        self.reject_privacy = threading.Event()
        self.pages = []
        self.bookmarks = load('user-bookmarks')['user_bookmark_list']['bookmarks']
        self.bookmarks[0]['reminder_at'] = '2099-03-02T13:00:00Z'
        self.writes = []

    def answer(self, request, body):
        url = urlsplit(request.path)
        query = parse_qs(url.query)
        method = request.command
        status = 200
        if url.path == '/search.json':
            words = query['q'][0]
            key = (words, query.get('type_filter', [None])[0], int(query['page'][0]))
            self.searches.append(key)
            if words == 'old':
                self.release.wait(9)
            data = load('search')
            data['topics'][0]['title'] = f'{words} topic hit'
            post = data['posts'][0]
            post.update(blurb=f'{words} excerpt', avatar_template='')
            if 'topic:' in words:
                data['posts'] += [dict(post, id=9002, topic_id=202, post_number=6),
                                  dict(post, id=9003, post_number=2)]
                if self.searches.count(key) == 1:
                    data, status = {'errors': ['try again']}, 503
        elif url.path == '/u/recent-searches.json':
            data = {'success': 'OK', 'recent_searches': ['previous'] if method == 'GET' else []}
        elif url.path == '/u/baba/bookmarks.json':
            page = int(query['page'][0])
            self.pages.append(page)
            data = {'user_bookmark_list': {'bookmarks': self.bookmarks if page == 0 else []}}
            if page == 1 and self.pages.count(1) == 1:
                data, status = {'errors': ['try again']}, 503
        elif url.path == '/bookmarks/42.json':
            if method == 'DELETE':
                self.bookmarks = [row for row in self.bookmarks if row['id'] != 42]
            data = {'success': 'OK'}
        elif url.path == '/leaderboard':
            data = '<title>Leaderboard</title><p>1. Alice</p>'
        elif url.path == '/user-badges/baba.json':
            data = load('user-badges')
        elif url.path == '/user_actions.json':
            action = load('user-actions')['user_actions'][0]
            kind = int(query['filter'][0])
            data = {'user_actions': [dict(action, action_type=kind, title=f'Activity {kind}',
                                           avatar_template='', post_number=3)]}
        elif url.path == '/u/baba.json':
            data = load('user-profile-full')
            data['user'].update(load('user-preferences')['user'])
            data['user'].update(username='baba', name='Baba', id=7, avatar_template='')
            if method == 'PUT' and 'hide_profile' in parse_qs(body):
                self.privacy_pending.set()
                self.reject_privacy.wait(9)
                data, status = {'errors': ['refused']}, 403
            elif method == 'PUT':
                data = {'success': 'OK'}
        elif url.path in ('/hot.json', '/new.json', '/unread.json', '/top.json'):
            data = self.feed(0)
            data['topic_list']['topics'][0]['title'] = url.path[1:] + ' only'
            if query.get('period') == ['weekly']:
                page = int(query['page'][0])
                data['topic_list']['topics'] = [dict(data['topic_list']['topics'][0],
                                                     id=601 + page, title=f'Weekly page {page}')]
                if page == 0:
                    data['topic_list']['more_topics_url'] = '/top.json?period=weekly&page=1'
                else:
                    data['topic_list'].pop('more_topics_url', None)
        else:
            return super().answer(request, body)
        self.requests.append(f'{method} {request.path}')
        if method != 'GET':
            self.writes.append((method, url.path, parse_qs(body, keep_blank_values=True)))
        page = url.path == '/leaderboard'
        payload = (data if page else json.dumps(data)).encode()
        request.send_response(status)
        request.send_header('Content-Type', 'text/html' if page else 'application/json')
        request.send_header('Content-Length', str(len(payload)))
        request.end_headers()
        try:
            request.wfile.write(payload)
        finally:
            if url.path == '/search.json' and words == 'old':
                self.old_answered.set()


def weekly_search(device):
    for label in ('搜索 linux.do', '筛选', '时间', '最近一周'):
        device.tap(device.wait_words(label))
    return device.wait_part('after:7 topic hit')


def feeds(device, site):
    weekly_search(device)
    device.key('4')
    device.wait_words('NativeDo')
    time.sleep(0.6)  # Twice the search debounce, before opening another search can cancel it.
    if site.searches.count(('after:7', None, 1)) != 1:
        raise FlowError('closing a filter-only search repeated the query')

    for label, feed in [('热门', 'hot'), ('新话题', 'new'), ('未读', 'unread'), ('排行', 'top')]:
        device.tap(device.wait_words('更多'))
        device.tap(device.wait_words(label))
        row = feed + '.json only'
        device.wait_part(row)
        if feed == 'hot':
            swipe_page(bounds(weekly_search(device)), forward=False)
            device.wait_part('after:7 topic hit')
            device.key('4')
            device.wait_part(row)
        if feed == 'top':
            device.tap(device.wait_part('本周'))
            row = 'Weekly page 0'
            device.wait_part(row)
            device.wait_part('Weekly page 1')
            # IDs 2 and 4 collide with period indexes; 11 and 98 exceed the period table.
            for title, path in [('运营反馈', 'feedback/2'), ('开发调优', 'develop/4'),
                                ('搞七捻三', 'gossip/11'), ('国内吹水', 'domestic/98')]:
                weekly_search(device)
                device.tap(device.wait_words('分类'))
                before = len(site.requests)
                device.tap(device.wait_part(title))
                device.wait_words(title)
                device.wait_part('Feedback only' if path == 'feedback/2' else 'Topic 101，')
                if f'GET /c/{path}/l/latest.json?page=0' not in site.requests[before:]:
                    raise FlowError(f'wrong category feed: {path}')
                device.key('4')
                device.wait_part(row)
        device.tap(device.wait_words('搜索 linux.do'))
        device.wait_words('previous')
        device.type('docker')
        device.tap(device.wait_words('标签'))
        before = len(site.requests)
        device.tap(device.wait_words('#docker'))
        device.wait_part('Topic 101，')
        device.wait_words('#docker')
        if 'GET /tag/docker/13/l/latest.json?page=0' not in site.requests[before:]:
            raise FlowError(f'{feed} did not open the tag feed')
        device.key('4')
        device.wait_part(row)
        device.key('4')
        device.wait_words('NativeDo')
        for tab in ('话题', '消息', '设置', '我的'):
            device.wait_words(tab)


def search(device, site):
    # With only six short posts the whole topic fits, so losing the reading anchor goes unnoticed.
    site.topics[101] = [make_post(101, n, f'Floor {n}', mine=n == 1) for n in range(1, 17)]
    device.tap(device.wait_words('搜索 linux.do'))
    device.wait_words('previous')
    device.type('old')
    wait_for('first query', lambda: ('old', None, 1) in site.searches, 10)
    device.type('next')
    device.wait_part('oldnext topic hit')
    site.release.set()
    wait_for('late search reply', site.old_answered.is_set, 10)
    device.tap(device.wait_words('帖子'))
    device.tap(device.wait_part('oldnext excerpt'))
    reading_top = bounds(device.wait_part('Floor 4'))[1]
    if not site.count(r'GET /t/101/4\.json'):
        raise FlowError('post search opened the topic without its floor')
    device.tap(device.wait_words('更多'))
    device.tap(device.wait_words('话题内搜索'))
    device.wait_words('显示为列表')
    device.type('Floor')
    device.tap(device.wait_words('加载失败，点击重试'))
    device.wait_words('第 1 条，共 2 条')
    if site.searches[-2:] != [('Floor topic:101', 'posts', 1)] * 2:
        raise FlowError('retry changed the scope or page')
    device.tap(device.wait_words('下一条搜索结果'))
    device.wait_words('第 2 条，共 2 条')
    device.tap(device.wait_words('上一条搜索结果'))
    device.wait_words('第 1 条，共 2 条')
    device.tap(device.wait_words('显示为列表'))
    device.wait_part('第 4 楼，Floor')
    device.tap(device.wait_part('第 2 楼，Floor'))
    device.wait_words('第 2 条，共 2 条')
    searches = len(site.searches)
    for system_back in (False, True):
        device.tap(device.wait_words('显示为列表'))
        device.wait_words('显示为消息')
        if system_back:
            device.key('4')
        else:
            device.tap(device.wait_words('返回'))
        device.wait_words('第 2 条，共 2 条')
        device.wait_words('显示为列表')
    if len(site.searches) != searches:
        raise FlowError('leaving the results list restarted the search')
    wait_for('second hit moved the reading window', lambda: (row := device.find_part('Floor 4')) is not None
             and bounds(row)[1] != reading_top, 10)
    device.key('4')
    device.wait_words('更多')
    wait_for('original reading position', lambda: (row := device.find_part('Floor 4')) is not None
             and bounds(row)[1] == reading_top, 10)
    device.key('4')
    device.wait_part('oldnext excerpt')
    device.key('4')
    device.wait_part('Topic 101，')


def bookmarks(device, site):
    device.tap(device.wait_words('书签'))
    retry = device.wait_part('点一下重试')
    device.wait_part('Welcome to NativeDo')
    if site.pages != [0, 1]:
        raise FlowError('the failed bookmark page retried without a tap')
    device.tap(retry)
    wait_for('retry of page one', lambda: site.pages == [0, 1, 1], 10)
    device.tap(device.wait_part('Welcome to NativeDo'))
    device.wait_part('Floor 2')
    if not site.count(r'GET /t/101/2\.json'):
        raise FlowError('bookmark did not open its linked post')
    device.key('4')
    device.hold(device.wait_part('Welcome to NativeDo'))
    device.tap(device.wait_words('编辑备注'))
    device.tap(device.wait_words('Baba'))
    device.type('Note')
    device.tap(device.wait_words('保存'))
    device.wait_part('备注：BabaNote')
    if site.writes != [('PUT', '/bookmarks/42.json', {
            'name': ['BabaNote'], 'reminder_at': ['2099-03-02T13:00:00Z']})]:
        raise FlowError('editing a note must preserve the pending reminder')
    device.hold(device.wait_part('Welcome to NativeDo'))
    device.tap(device.wait_words('取消书签'))
    wait_for('bookmark removal', lambda: device.find_part('Welcome to NativeDo') is None
             and device.find_part('How to configure') is not None, 15)
    if [write[:2] for write in site.writes] != [('PUT', '/bookmarks/42.json'),
                                                ('DELETE', '/bookmarks/42.json')]:
        raise FlowError('bookmark edit or removal targeted the wrong record')
    device.key('4')
    device.wait_words('@baba')


def activity(device):
    for _ in range(5):
        strip = device.find('回复')
        if strip is not None and bounds(strip)[1] < 300:
            break
        device.swipe(1020, 230)
    else:
        raise FlowError('profile tabs did not pin above the bottom navigation')
    device.wait_part('Activity 4')
    for label, result in [('回复', 'Activity 5'), ('点赞', 'Activity 1'), ('徽章', '活跃用户:')]:
        device.tap(device.wait_words(label))
        device.wait_part(result)


def preferences(device, site):
    device.tap(device.wait_words('搜索设置'))
    device.wait_words('返回')
    device.type('偏好')
    device.wait_words('设置 > 偏好设置')
    device.tap(device.wait_words('隐私'))
    label = '隐藏公开资料与在线状态'
    messages = '允许用户给我发私信'
    if device.wait_words(messages).get('checked') != 'true':
        raise FlowError('privacy settings did not reflect the site')
    before = len(site.writes)
    device.tap(device.wait_words(label))
    wait_for('pending privacy save', site.privacy_pending.is_set, 5)
    device.tap(device.wait_words(label))
    device.tap(device.wait_words(messages))
    wait_for('second switch saved independently', lambda: len(site.writes) > before, 5)
    site.reject_privacy.set()
    device.wait_words('没能保存')
    device.wait_words('refused')
    device.tap(device.wait_words('确定'))
    if any(device.wait_words(row).get('checked') != 'false' for row in (label, messages)):
        raise FlowError('the refusal must roll back only the rejected switch')
    if site.writes[before:] != [
            ('PUT', '/u/baba.json', {'allow_private_messages': ['false']}),
            ('PUT', '/u/baba.json', {'hide_profile': ['true']})]:
        raise FlowError('refused preference was replayed or left enabled')
    device.key('4')
    device.wait_words('偏好')
    device.wait_words('设置 > 偏好设置')
    device.swipe(980, 420)
    browser = device.wait_words('浏览器设置')
    device.tap(browser)
    device.wait_words('打开链接')
    device.key('4')
    device.wait_words('偏好')
    if bounds(device.wait_words('浏览器设置'))[1] != bounds(browser)[1]:
        raise FlowError('returning from browser settings moved the search results')
    device.key('4')
    device.wait_words('搜索设置')
    for _ in range(6):
        jump = device.find('跳转话题')
        if jump is not None and bounds(jump)[3] < bounds(device.wait_words('我的'))[1]:
            break
        device.swipe(1050, 230)
    device.wait_words('渲染测试帖')
    device.tap(device.wait_words('跳转话题'))
    device.tap(device.wait_words('话题 ID 或链接'))
    device.type('0')
    device.tap(device.wait_words('打开'))
    device.wait_words('0')
    device.type('103')
    device.tap(device.wait_words('打开'))
    device.wait_words('Topic 103')
    if site.last_topic() != 103 or site.count(r'GET /t/0\b'):
        raise FlowError('invalid debug jump or wrong topic')
    device.key('4')
    device.tap(device.wait_words('搜索设置'))
    device.wait_words('返回')
    device.type('排行榜')
    device.wait_part('设置 > 站点页面')
    device.tap(device.wait_words('排行榜'))
    device.wait_words('搜索设置')
    if site.count('GET /leaderboard'):
        raise FlowError('locating the leaderboard opened it without confirmation')
    device.tap(device.wait_words('排行榜'))
    wait_for('leaderboard opened in the browser', lambda: site.count('GET /leaderboard'), 10)


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('output', type=Path)
    args = parser.parse_args()
    if not os.getenv('ANDROID_SERIAL') or not PACKAGE.endswith('.fixture'):
        parser.error('select an isolated ANDROID_SERIAL and disable the legacy control')
    args.output.mkdir(parents=True, exist_ok=True)
    device, site = Device(args.output), DiscoverySite()
    site.start()
    adb('reverse', f'tcp:{PORT}', f'tcp:{PORT}')
    try:
        sign_in(device, site)
        home(device, site)
        feeds(device, site)
        search(device, site)
        profile(device, site)
        bookmarks(device, site)
        activity(device)
        settings(device)
        preferences(device, site)
        check(observe())
        print('Discovery passed')
    finally:
        adb('reverse', '--remove', f'tcp:{PORT}', check=False)
