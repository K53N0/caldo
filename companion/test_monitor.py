import unittest
import monitor
from monitor import kwh, watts, stop_reason, night, chart
from radio import Radio

class Monitoring(unittest.TestCase):
    def setUp(self):
        self.c=dict(minutes=120,away=10,drop=2,night_start=23,night_end=7)
        self.r=dict(ts=8000,on=True,mode='Auto',target=20,temp=18)

    def test_energy(self):
        self.assertEqual(watts(self.r),1600)
        self.assertEqual(watts(dict(self.r,temp=20)),2)
        self.assertEqual(watts(dict(self.r,mode='Low')),1200)
        self.assertEqual(watts(dict(self.r,mode='High')),2000)
        self.assertEqual(watts(dict(self.r,on=False)),2)
        self.assertAlmostEqual(kwh([dict(ts=t,watts=1200) for t in (0,60,120,9999)]),.04)

    def test_stops(self):
        self.assertEqual(stop_reason(self.c,self.r,800,8000,[]),'Runtime limit')
        self.assertEqual(stop_reason(self.c,self.r,7000,7400,[]),'Phone away')
        self.assertEqual(stop_reason(self.c,self.r,7000,7500,[dict(ts=7700,temp=20)]),'Temperature drop')
        self.assertFalse(stop_reason(self.c,self.r,7000,7500,[dict(ts=7699,temp=20)]))
        self.assertFalse(stop_reason(self.c,dict(self.r,on=False),0,0,[]))
        # 14/12 18:33: 22 to 20 degrees in the first minute after a start is not an open window
        self.assertFalse(stop_reason(self.c,self.r,7923,7990,[dict(ts=7930,temp=20)]))

    def test_chart_keeps_extremes(self):
        rows=[dict(ts=t,temp=v) for t,v in [(0,20),(60,17.5),(120,23),(240,20.5),(300,21)]]
        self.assertEqual(chart(rows),[[60,17.5],[120,23],[240,20.5],[300,21]])
        self.assertEqual(chart([]),[])

    def test_vpn_phone_counts_as_present(self):
        seen=[]
        old=monitor.on_lan, monitor.reachable
        try:
            monitor.on_lan=lambda c: False
            monitor.reachable=lambda a: seen.append(a) or a=='10.6.0.2'
            self.assertTrue(monitor.present(dict(phone_vpn='10.6.0.2')))
            self.assertFalse(monitor.present(dict(phone_vpn='10.6.0.3')))
            self.assertFalse(monitor.present({}))
            monitor.on_lan=lambda c: True
            self.assertTrue(monitor.present({}))
        finally:
            monitor.on_lan, monitor.reachable = old
        self.assertEqual(seen,['10.6.0.2','10.6.0.3'])

    def test_quiet(self):
        self.assertTrue(night(self.c,23))
        self.assertTrue(night(self.c,6))
        self.assertFalse(night(self.c,7))
        self.assertFalse(night(dict(self.c,night_start=7),7))

    def test_no_start(self):
        for command in [{'D03102':1},{'D0310A':3},{'D0310E':30}]:
            with self.assertRaises(ValueError): Radio.set(None,command)
