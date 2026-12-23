import React, { useEffect, useState } from 'react';
import { BASE_URL } from "../../api/AxiosClient";
import {  View,
  ScrollView,
  TextInput,
  Pressable,
  ActivityIndicator,
} from 'react-native';
import { Dropdown } from 'react-native-element-dropdown';
import { styles } from '../ExpenseReport/styles'; // adjust path
import AppText from '../../components/AppText/AppText';
import { rw } from '../../utils/responsive';
import { colors } from '../../utils/Colors';
import Toast from 'react-native-toast-message';
import { useGetSubmitCheckout } from '../../api/query/CustomerApi'; // ← add this hook
import { ArrowDownIcon } from '../../assets/svgs/SvgsFile';
import axios from 'axios';
import store from '../../components/redux/Store';
import axiosClient from '../../api/AxiosClient';
import useLocationHook from '../../api/hooks/uselocationhook';
import VoiceInputButton, { useVoiceLanguage, VoiceLanguageToggle } from '../../components/VoiceInput';

interface VisitReportProps {
  navigation: any;
  route: any;
}

interface VisitType {
  id: number;
  name: string; // or 'visit_type_name' depending on actual response
}

const VisitReport: React.FC<VisitReportProps> = ({ navigation, route }) => {
  const { checkin_id, entity_type, entity_id, latitude, longitude, customerData } = route.params || {};
  const [activeCheckin, setActiveCheckin] = useState<any>(null);
  const [activeCheckinLoading, setActiveCheckinLoading] = useState(false);
  const [description, setDescription] = useState('');
  // Voice typing: the remark text before the mic was tapped, and (iOS) what is heard so far.
  const [voiceLanguage, setVoiceLanguage] = useVoiceLanguage();
  const [voiceBase, setVoiceBase] = useState<string | null>(null);
  const [voicePartial, setVoicePartial] = useState('');
  const joinRemark = (base: string, spoken: string) =>
    spoken ? (base.trim() ? `${base.trimEnd()} ${spoken}` : spoken) : base;
  const [visitType, setVisitType] = useState<string | null>(null);
  const [loading, setLoading] = useState(false);
  console.log(checkin_id, 'checkin_idcheckin_idcheckin_id');
  const { mutateAsync: submitCheckout } = useGetSubmitCheckout(); // your checkout mutation
  const [visitTypes, setVisitTypes] = useState<VisitType[]>([]);
  const [visitTypesLoading, setVisitTypesLoading] = useState(true);
  const [visitTypesError, setVisitTypesError] = useState(false);
  const { coords } = useLocationHook();
  const checkoutLatitude = latitude ?? coords?.latitude;
  const checkoutLongitude = longitude ?? coords?.longitude;

  const getCheckoutContext = async () => {
    if (checkin_id && entity_type && entity_id) {
      return { checkin_id, entity_type, entity_id };
    }

    if (activeCheckin?.checkin_id && activeCheckin?.entity_type && activeCheckin?.entity_id) {
      return activeCheckin;
    }

    setActiveCheckinLoading(true);
    try {
      const response = await axiosClient.get('api/getCurrentOpenCheckin');
      const openCheckin = response?.data?.open_checkin;
      if (response?.data?.has_open_checkin && openCheckin) {
        setActiveCheckin(openCheckin);
        return openCheckin;
      }
      return null;
    } finally {
      setActiveCheckinLoading(false);
    }
  };

  const handleSubmit = async () => {
    if (!description.trim()) {
      Toast.show({
        type: 'error',
        text1: 'Description required',
        text2: 'Please enter visit details',
        position: 'top',
      });
      return;
    }
    
    if (!visitType) {
      Toast.show({ type: 'error', text1: 'Visit Type required', text2: 'Please select a visit type' });
      return;
    }

    let checkoutContext;
    try {
      checkoutContext = await getCheckoutContext();
    } catch (error: any) {
      Toast.show({
        type: 'error',
        text1: 'Unable to verify active visit',
        text2: error?.response?.data?.message || 'Please try again',
        position: 'top',
      });
      return;
    }

    if (!checkoutContext?.checkin_id || !checkoutContext?.entity_type || !checkoutContext?.entity_id) {
      Toast.show({
        type: 'error',
        text1: 'No active check-in found',
        text2: 'Please check in before submitting a visit report',
        position: 'top',
      });
      return;
    }

    if (checkoutLatitude == null || checkoutLongitude == null) {
      Toast.show({
        type: 'error',
        text1: 'Location not available',
        text2: 'Please enable location and try again',
        position: 'top',
      });
      return;
    }

    setLoading(true);

    const payload = {
      checkin_id: checkoutContext.checkin_id,
      entity_type: checkoutContext.entity_type,
      entity_id: checkoutContext.entity_id,
      checkout_latitude: checkoutLatitude,
      checkout_longitude: checkoutLongitude,
      description: description.trim(),
      visit_type_id: visitType,
      //   visit_type_id: visitType ? parseInt(visitType) : undefined, // if your API expects ID
      // Optional: next_visit: "2026-03-10 11:00:00" – add if needed
    };

    console.log(payload, 'payloadpayloadpayload');

    try {
      const res = await submitCheckout(payload);
      console.log(res?.data, 'res?.datares?.data');
      if (res?.data?.status === true || res?.data?.status === 'success') {
        Toast.show({
          type: 'success',
          text1: res?.data?.message,
          text2: 'Visit report submitted',
          position: 'top',
          visibilityTime: 3000,
        });

        // Go back to previous screen (CustomerDetails)
        navigation.goBack();
      } else {
        Toast.show({
          type: 'error',
          text1: 'Checkout failed',
          text2: res?.data?.message || 'Please try again',
          position: 'top',
        });
      }
    } catch (error: any) {
      console.log('Checkout error:', error?.response);
      Toast.show({
        type: 'error',
        text1: 'Failed',
        text2: error?.response?.data?.message || 'Could not complete checkout',
        position: 'top',
      });
    } finally {
      setLoading(false);
    }
  };

  // Fetch Visit Types from API
  useEffect(() => {
    const fetchVisitTypes = async () => {
      try {
        setVisitTypesLoading(true);
        setVisitTypesError(false);
        const token = store.getState().auth?.token;
        const response = await axios.get(`${BASE_URL}api/getVisitTypes`, {
          headers: {
            Authorization: `Bearer ${token}`,
            'Content-Type': 'application/json',
            Accept: 'application/json',
          },
        });

        // Adjust this based on actual API response structure
        const rawData = response.data?.data || [];
        console.log(rawData, 'resssssss')
        const transformedData: VisitType[] = rawData.map((item: any) => ({
          label: item.type_name,
          value: item.type_id,
        }));
        setVisitTypes(transformedData);
      } catch (error: any) {
        console.error('Failed to fetch visit types:', error?.response || error);
        setVisitTypesError(true);
        Toast.show({
          type: 'error',
          text1: 'Failed to load visit types',
          text2: 'Please try again later',
          position: 'top',
        });
      } finally {
        setVisitTypesLoading(false);
      }
    };

    fetchVisitTypes();
  }, []);

  return (
    <View style={styles.container}>
      <ScrollView
        style={[styles.container, { paddingHorizontal: rw(18) }]}
        contentContainerStyle={{ paddingBottom: 140 }}
      >
        <View style={{ height: 12 }} />
        <AppText size={20} color={colors.black} family="InterBold" >
          Visit Report & Checkout
        </AppText>

        {/* Optional: Show customer name */}
        {customerData && (
          <AppText size={16} color="#555">
            Customer: {customerData?.legal_name || customerData?.shop_name || 'Unknown'}
          </AppText>
        )}

        {/* Visit Type Dropdown */}
        <View style={{ marginTop: rw(24) }}>
          <AppText size={14} color="#000" family="InterBold">
            Visit Type *
          </AppText>
          <Dropdown
            style={[styles.UserBox, { marginTop: rw(8), paddingHorizontal: rw(12) }]}
            placeholderStyle={{ color: '#718096', fontSize: rw(14) }}
            selectedTextStyle={{ color: '#000', fontSize: rw(14) }}
            data={visitTypes}
            maxHeight={300}
            labelField="label"      // ← Using label key
            valueField="value"      // ← Using value key
            placeholder={
              visitTypesLoading
                ? 'Loading visit types...'
                : visitTypesError
                  ? 'Failed to load types'
                  : 'Select visit type'
            }
            value={visitType}
            onChange={(item) => setVisitType(item?.value)}
            renderRightIcon={() => <ArrowDownIcon />}
            disable={visitTypesLoading || visitTypesError}
          />

          {visitTypesError && (
            <AppText size={12} color="red" style={{ marginTop: 4 }}>
              Failed to load visit types. Please refresh.
            </AppText>
          )}
        </View>

        {/* Description */}
        <View style={{ marginTop: rw(24) }}>
          <View style={{ flexDirection: 'row', alignItems: 'center', justifyContent: 'space-between' }}>
            <AppText size={14} color="#000" family="InterBold">
              Description / Remarks *
            </AppText>
            <VoiceLanguageToggle value={voiceLanguage} onChange={setVoiceLanguage} />
          </View>
          <View style={{ marginTop: rw(8) }}>
            <TextInput
              style={[styles.todayInput, { minHeight: 120, paddingRight: rw(60), paddingBottom: rw(16), textAlignVertical: 'top' }]}
              placeholder="Enter details of the visit, or tap the mic to speak..."
              placeholderTextColor="#718096"
              multiline
              numberOfLines={6}
              editable={voiceBase === null}
              value={voiceBase !== null ? joinRemark(voiceBase, voicePartial) : description}
              onChangeText={setDescription}
            />
            <View style={{ position: 'absolute', right: rw(10), bottom: rw(10) }}>
              <VoiceInputButton
                language={voiceLanguage}
                onListeningChange={listening => {
                  setVoicePartial('');
                  setVoiceBase(listening ? description : null);
                }}
                onPartial={setVoicePartial}
                onText={text => setDescription(previous => joinRemark(previous, text))}
              />
            </View>
          </View>
          {voiceBase !== null && (
            <AppText size={12} color="#E53935" style={{ marginTop: rw(6) }}>
              Listening... tap the mic again to stop.
            </AppText>
          )}
        </View>

        {/* Submit Button */}
        <View style={{ height: 70 }} />
        <Pressable
          style={[
            {
              backgroundColor: loading || activeCheckinLoading || visitTypesLoading || !visitType ? 'rgba(0,0,0,0.3)' : colors.blue,
              paddingVertical: rw(14),
              borderRadius: rw(12),
              alignItems: 'center',
              marginTop: rw(40),
            },
            loading && { opacity: 0.7 },
          ]}
          onPress={handleSubmit}
          disabled={loading || activeCheckinLoading || visitTypesLoading || !visitType}
        >
          {loading ? (
            <ActivityIndicator color="white" />
          ) : (
            <AppText size={16} color="white" family="InterSemiBold">
              {activeCheckinLoading ? 'Checking active visit...' : 'Submit Report & Check Out'}
            </AppText>
          )}
        </Pressable>

        <View style={{ height: 60 }} />
      </ScrollView>
    </View>
  );
};

export default VisitReport;
